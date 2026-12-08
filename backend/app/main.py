from __future__ import annotations

import asyncio
import ipaddress
import logging
import os
import threading
import time
from collections import deque
from dataclasses import dataclass
from typing import Any, Callable, Literal, Mapping, Protocol

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from openai import (
    APIConnectionError,
    APIStatusError,
    APITimeoutError,
    AsyncOpenAI,
    OpenAIError,
    RateLimitError,
)
from pydantic import BaseModel, ConfigDict, Field, model_validator

MAX_MESSAGES = 20
MAX_MESSAGE_CHARS = 4_000
MAX_TOTAL_CHARS = 16_000
MAX_OUTPUT_TOKENS = 400
PROVIDER_TIMEOUT_SECONDS = 30
GROQ_BASE_URL = "https://api.groq.com/openai/v1"
DEFAULT_GROQ_MODEL = "openai/gpt-oss-120b"
DEFAULT_OPENAI_MODEL = "gpt-4.1-mini"
SUPPORTED_PROVIDERS = {"groq", "openai"}
SYSTEM_INSTRUCTIONS = (
    "You are NAVI, a friendly and concise personal assistant. "
    "Answer in the user's language when practical. Be clear when you are uncertain."
)
logger = logging.getLogger("navi.backend")


class ProviderConfigurationError(Exception):
    """Raised when the selected provider is missing required configuration."""


class AIProviderTimeout(Exception):
    pass


class AIProviderBusy(Exception):
    pass


class AIProviderFailure(Exception):
    def __init__(self, provider_error_type: str = "ProviderError") -> None:
        super().__init__()
        self.provider_error_type = provider_error_type


class AIProvider(Protocol):
    name: str

    async def generate(self, messages: list[dict[str, str]]) -> str: ...


@dataclass(slots=True)
class OpenAICompatibleResponsesProvider:
    """Adapter for providers exposing the OpenAI Responses API shape."""

    name: str
    client: Any
    model: str
    supports_store_parameter: bool

    async def generate(self, messages: list[dict[str, str]]) -> str:
        request: dict[str, Any] = {
            "model": self.model,
            "instructions": SYSTEM_INSTRUCTIONS,
            "input": messages,
            "max_output_tokens": MAX_OUTPUT_TOKENS,
        }
        if self.supports_store_parameter:
            request["store"] = False

        try:
            response = await self.client.responses.create(**request)
        except (asyncio.TimeoutError, APITimeoutError) as exception:
            raise AIProviderTimeout from exception
        except RateLimitError as exception:
            raise AIProviderBusy from exception
        except (APIConnectionError, APIStatusError, OpenAIError) as exception:
            raise AIProviderFailure(type(exception).__name__) from exception

        reply = getattr(response, "output_text", "")
        return reply.strip() if isinstance(reply, str) else ""


def build_provider(
    env: Mapping[str, str] | None = None,
    client_factory: Callable[..., Any] = AsyncOpenAI,
) -> AIProvider:
    """Create the configured provider; a new provider can implement AIProvider."""
    config = os.environ if env is None else env
    provider_name = config.get("AI_PROVIDER", "groq").strip().lower()
    if provider_name not in SUPPORTED_PROVIDERS:
        raise ProviderConfigurationError("AI_PROVIDER must be 'groq' or 'openai'.")

    if provider_name == "groq":
        key_name = "GROQ_API_KEY"
        model = config.get("GROQ_MODEL", DEFAULT_GROQ_MODEL).strip() or DEFAULT_GROQ_MODEL
        client_options: dict[str, Any] = {"base_url": GROQ_BASE_URL}
        supports_store_parameter = False
    else:
        key_name = "OPENAI_API_KEY"
        model = config.get("OPENAI_MODEL", DEFAULT_OPENAI_MODEL).strip() or DEFAULT_OPENAI_MODEL
        client_options = {}
        supports_store_parameter = True

    api_key = config.get(key_name, "").strip()
    if not api_key:
        raise ProviderConfigurationError(f"{key_name} is not configured.")

    client = client_factory(
        api_key=api_key,
        timeout=PROVIDER_TIMEOUT_SECONDS,
        max_retries=0,
        **client_options,
    )
    return OpenAICompatibleResponsesProvider(
        name=provider_name,
        client=client,
        model=model,
        supports_store_parameter=supports_store_parameter,
    )


class ChatMessage(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=MAX_MESSAGE_CHARS)

    @model_validator(mode="after")
    def content_must_not_be_blank(self) -> ChatMessage:
        if not self.content.strip():
            raise ValueError("Message content cannot be blank")
        return self


class ChatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    messages: list[ChatMessage] = Field(min_length=1, max_length=MAX_MESSAGES)

    @model_validator(mode="after")
    def enforce_request_limits(self) -> ChatRequest:
        if self.messages[-1].role != "user":
            raise ValueError("The latest message must be from the user")
        if sum(len(message.content) for message in self.messages) > MAX_TOTAL_CHARS:
            raise ValueError("Conversation is too long")
        return self


class SlidingWindowRateLimiter:
    """Per-process IP limit. Use a shared store if the service is scaled out."""

    def __init__(
        self,
        max_requests: int = 10,
        window_seconds: int = 60,
        clock: Any = time.monotonic,
    ) -> None:
        self.max_requests = max_requests
        self.window_seconds = window_seconds
        self._clock = clock
        self._requests: dict[str, deque[float]] = {}
        self._lock = threading.Lock()

    def allow(self, key: str) -> bool:
        now = self._clock()
        with self._lock:
            requests = self._requests.setdefault(key, deque())
            while requests and now - requests[0] >= self.window_seconds:
                requests.popleft()
            if len(requests) >= self.max_requests:
                return False
            requests.append(now)
            if len(self._requests) > 10_000:
                self._requests = {
                    ip: recent
                    for ip, recent in self._requests.items()
                    if recent and now - recent[-1] < self.window_seconds
                }
            return True


def _client_ip(request: Request) -> str:
    # Render places the original client address first in this forwarded list.
    forwarded = request.headers.get("x-forwarded-for", "").split(",", maxsplit=1)[0].strip()
    peer = forwarded or (request.client.host if request.client else "unknown")
    try:
        return str(ipaddress.ip_address(peer))
    except ValueError:
        return "unknown"


def _error(status_code: int, code: str, message: str) -> JSONResponse:
    return JSONResponse(
        status_code=status_code,
        content={"error": {"code": code, "message": message}},
    )


def create_app(
    *,
    provider: AIProvider | None = None,
    provider_factory: Callable[[], AIProvider] = build_provider,
    rate_limit: int = 10,
    rate_window_seconds: int = 60,
) -> FastAPI:
    app = FastAPI(title="NAVI AI Backend", docs_url=None, redoc_url=None)
    app.state.ai_provider = provider
    app.state.provider_factory = provider_factory
    app.state.rate_limiter = SlidingWindowRateLimiter(rate_limit, rate_window_seconds)

    @app.exception_handler(RequestValidationError)
    async def invalid_request_handler(
        _request: Request, _exception: RequestValidationError
    ) -> JSONResponse:
        # Do not echo invalid values because they may contain private message text.
        return _error(400, "invalid_request", "Permintaan chat tidak valid atau terlalu panjang.")

    @app.get("/health")
    async def health() -> dict[str, str]:
        return {"status": "ok"}

    @app.post("/v1/chat")
    async def chat(payload: ChatRequest, request: Request) -> JSONResponse:
        if not app.state.rate_limiter.allow(_client_ip(request)):
            return _error(429, "rate_limited", "Terlalu banyak pesan. Coba lagi sebentar.")

        current_provider = app.state.ai_provider
        if current_provider is None:
            try:
                current_provider = app.state.provider_factory()
            except ProviderConfigurationError:
                return _error(503, "backend_not_configured", "Layanan AI belum dikonfigurasi.")
            app.state.ai_provider = current_provider

        api_messages = [message.model_dump() for message in payload.messages]
        try:
            reply = await asyncio.wait_for(
                current_provider.generate(api_messages),
                timeout=PROVIDER_TIMEOUT_SECONDS + 2,
            )
            if not reply:
                return _error(502, "empty_provider_response", "NAVI belum menerima jawaban. Coba lagi.")
            return JSONResponse(content={"reply": reply})
        except (asyncio.TimeoutError, AIProviderTimeout):
            return _error(504, "provider_timeout", "NAVI membutuhkan waktu terlalu lama. Coba lagi.")
        except AIProviderBusy:
            return _error(503, "provider_busy", "Layanan AI sedang sibuk. Coba lagi sebentar.")
        except AIProviderFailure as exception:
            # Log only provider name and exception class, never key or conversation text.
            logger.warning(
                "AI provider request failed (provider=%s, error=%s)",
                current_provider.name,
                exception.provider_error_type,
            )
            return _error(502, "provider_error", "NAVI gagal memproses pesan. Coba lagi nanti.")

    return app


app = create_app()
