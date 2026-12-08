from __future__ import annotations

import asyncio
import ipaddress
import logging
import os
import threading
import time
from collections import deque
from typing import Any, Literal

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
DEFAULT_MODEL = "gpt-4.1-mini"
SYSTEM_INSTRUCTIONS = (
    "You are NAVI, a friendly and concise personal assistant. "
    "Answer in the user's language when practical. Be clear when you are uncertain."
)
logger = logging.getLogger("navi.backend")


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
    openai_client: Any | None = None,
    rate_limit: int = 10,
    rate_window_seconds: int = 60,
) -> FastAPI:
    app = FastAPI(title="NAVI AI Backend", docs_url=None, redoc_url=None)
    app.state.openai_client = openai_client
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

        client = app.state.openai_client
        if client is None:
            api_key = os.environ.get("OPENAI_API_KEY", "").strip()
            if not api_key:
                return _error(503, "backend_not_configured", "Layanan AI belum dikonfigurasi.")
            client = AsyncOpenAI(
                api_key=api_key,
                timeout=PROVIDER_TIMEOUT_SECONDS,
                max_retries=0,
            )
            app.state.openai_client = client

        model = os.environ.get("OPENAI_MODEL", DEFAULT_MODEL).strip() or DEFAULT_MODEL
        api_messages = [message.model_dump() for message in payload.messages]
        try:
            response = await asyncio.wait_for(
                client.responses.create(
                    model=model,
                    instructions=SYSTEM_INSTRUCTIONS,
                    input=api_messages,
                    max_output_tokens=MAX_OUTPUT_TOKENS,
                    store=False,
                ),
                timeout=PROVIDER_TIMEOUT_SECONDS + 2,
            )
            reply = getattr(response, "output_text", "")
            if not isinstance(reply, str) or not reply.strip():
                return _error(502, "empty_provider_response", "NAVI belum menerima jawaban. Coba lagi.")
            return JSONResponse(content={"reply": reply.strip()})
        except (asyncio.TimeoutError, APITimeoutError):
            return _error(504, "provider_timeout", "NAVI membutuhkan waktu terlalu lama. Coba lagi.")
        except RateLimitError:
            return _error(503, "provider_busy", "Layanan AI sedang sibuk. Coba lagi sebentar.")
        except (APIConnectionError, APIStatusError, OpenAIError) as exception:
            # Log only the exception class. Never log keys, request bodies, or provider text.
            logger.warning("OpenAI provider request failed (%s)", type(exception).__name__)
            return _error(502, "provider_error", "NAVI gagal memproses pesan. Coba lagi nanti.")

    return app


app = create_app()
