from __future__ import annotations

import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock

import httpx
import pytest
from fastapi.testclient import TestClient
from openai import APIConnectionError, RateLimitError

from app.main import (
    DEFAULT_GROQ_MODEL,
    GROQ_BASE_URL,
    AIProviderBusy,
    MAX_MESSAGES,
    OpenAICompatibleResponsesProvider,
    ProviderConfigurationError,
    SlidingWindowRateLimiter,
    build_provider,
    create_app,
)


def _mock_provider(
    name: str = "groq",
    *,
    output: str = "Halo, saya NAVI.",
    side_effect=None,
):
    client = SimpleNamespace(
        responses=SimpleNamespace(
            create=AsyncMock(
                return_value=SimpleNamespace(output_text=output),
                side_effect=side_effect,
            )
        )
    )
    provider = OpenAICompatibleResponsesProvider(
        name=name,
        client=client,
        model=DEFAULT_GROQ_MODEL if name == "groq" else "gpt-4.1-mini",
        supports_store_parameter=name == "openai",
    )
    return provider, client


def _messages(text: str = "Halo") -> list[dict[str, str]]:
    return [{"role": "user", "content": text}]


def test_build_provider_defaults_to_groq_and_configures_compatible_client() -> None:
    calls = []

    def client_factory(**kwargs):
        calls.append(kwargs)
        return object()

    provider = build_provider(
        {"GROQ_API_KEY": "test-only-groq-key"},
        client_factory=client_factory,
    )

    assert isinstance(provider, OpenAICompatibleResponsesProvider)
    assert provider.name == "groq"
    assert provider.model == DEFAULT_GROQ_MODEL
    assert provider.supports_store_parameter is False
    assert calls == [
        {
            "api_key": "test-only-groq-key",
            "timeout": 30,
            "max_retries": 0,
            "base_url": GROQ_BASE_URL,
        }
    ]


def test_build_provider_supports_openai_configuration() -> None:
    calls = []

    def client_factory(**kwargs):
        calls.append(kwargs)
        return object()

    provider = build_provider(
        {
            "AI_PROVIDER": "openai",
            "OPENAI_API_KEY": "test-only-openai-key",
            "OPENAI_MODEL": "unit-test-model",
        },
        client_factory=client_factory,
    )

    assert isinstance(provider, OpenAICompatibleResponsesProvider)
    assert provider.name == "openai"
    assert provider.model == "unit-test-model"
    assert provider.supports_store_parameter is True
    assert calls == [
        {
            "api_key": "test-only-openai-key",
            "timeout": 30,
            "max_retries": 0,
        }
    ]


def test_build_provider_rejects_unknown_provider() -> None:
    with pytest.raises(ProviderConfigurationError):
        build_provider({"AI_PROVIDER": "unknown"}, client_factory=lambda **_: None)


def test_groq_responses_request_is_mocked_and_omits_unsupported_store() -> None:
    provider, client = _mock_provider("groq")

    result = asyncio.run(provider.generate(_messages()))

    assert result == "Halo, saya NAVI."
    client.responses.create.assert_awaited_once()
    call = client.responses.create.await_args.kwargs
    assert call["model"] == DEFAULT_GROQ_MODEL
    assert call["input"] == _messages()
    assert call["max_output_tokens"] == 400
    assert "store" not in call


def test_openai_responses_request_is_mocked_and_disables_storage() -> None:
    provider, client = _mock_provider("openai")

    result = asyncio.run(provider.generate(_messages()))

    assert result == "Halo, saya NAVI."
    client.responses.create.assert_awaited_once()
    call = client.responses.create.await_args.kwargs
    assert call["model"] == "gpt-4.1-mini"
    assert call["max_output_tokens"] == 400
    assert call["store"] is False


def test_health_does_not_require_provider_key() -> None:
    with TestClient(create_app()) as client:
        response = client.get("/health")

    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_chat_endpoint_keeps_response_format_and_uses_provider_abstraction() -> None:
    provider, client_mock = _mock_provider()
    with TestClient(create_app(provider=provider)) as client:
        response = client.post("/v1/chat", json={"messages": _messages()})

    assert response.status_code == 200
    assert response.json() == {"reply": "Halo, saya NAVI."}
    client_mock.responses.create.assert_awaited_once()


def test_chat_rejects_too_many_messages_without_echoing_content() -> None:
    messages = [{"role": "user", "content": "private message"}] * (MAX_MESSAGES + 1)
    provider, _ = _mock_provider()
    with TestClient(create_app(provider=provider)) as client:
        response = client.post("/v1/chat", json={"messages": messages})

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_request"
    assert "private message" not in response.text


def test_chat_rejects_oversized_message() -> None:
    provider, _ = _mock_provider()
    with TestClient(create_app(provider=provider)) as client:
        response = client.post("/v1/chat", json={"messages": _messages("x" * 4_001)})

    assert response.status_code == 400


def test_chat_rejects_history_over_total_character_limit() -> None:
    messages = [
        {"role": "user" if index % 2 == 0 else "assistant", "content": "x" * 4_000}
        for index in range(5)
    ]
    provider, _ = _mock_provider()
    with TestClient(create_app(provider=provider)) as client:
        response = client.post("/v1/chat", json={"messages": messages})

    assert response.status_code == 400


def test_chat_requires_latest_message_to_be_from_user() -> None:
    messages = [
        {"role": "user", "content": "Halo"},
        {"role": "assistant", "content": "Hai"},
    ]
    provider, _ = _mock_provider()
    with TestClient(create_app(provider=provider)) as client:
        response = client.post("/v1/chat", json={"messages": messages})

    assert response.status_code == 400


def test_missing_selected_provider_key_returns_safe_configuration_error(monkeypatch) -> None:
    for key in ("AI_PROVIDER", "GROQ_API_KEY", "GROQ_MODEL", "OPENAI_API_KEY", "OPENAI_MODEL"):
        monkeypatch.delenv(key, raising=False)
    with TestClient(create_app()) as client:
        response = client.post("/v1/chat", json={"messages": _messages()})

    assert response.status_code == 503
    assert response.json()["error"]["code"] == "backend_not_configured"


def test_provider_timeout_returns_gateway_timeout() -> None:
    provider, _ = _mock_provider(side_effect=asyncio.TimeoutError())
    with TestClient(create_app(provider=provider)) as client:
        response = client.post("/v1/chat", json={"messages": _messages()})

    assert response.status_code == 504
    assert response.json()["error"]["code"] == "provider_timeout"


def test_provider_rate_limit_maps_to_busy_and_returns_service_unavailable() -> None:
    request = httpx.Request("POST", "https://api.example.test/v1/responses")
    response = httpx.Response(429, request=request)
    provider, _ = _mock_provider(side_effect=RateLimitError("rate limited", response=response, body=None))

    with pytest.raises(AIProviderBusy):
        asyncio.run(provider.generate(_messages()))

    with TestClient(create_app(provider=provider)) as client:
        result = client.post("/v1/chat", json={"messages": _messages()})

    assert result.status_code == 503
    assert result.json()["error"]["code"] == "provider_busy"


def test_chat_rejects_empty_provider_response() -> None:
    for output in ("", " \t\n "):
        provider, _ = _mock_provider(output=output)
        with TestClient(create_app(provider=provider)) as client:
            response = client.post("/v1/chat", json={"messages": _messages()})

        assert response.status_code == 502
        assert response.json()["error"]["code"] == "empty_provider_response"


def test_provider_failure_does_not_expose_exception_details(caplog) -> None:
    provider, _ = _mock_provider("openai", side_effect=APIConnectionError(request=None))
    with TestClient(create_app(provider=provider)) as client:
        response = client.post("/v1/chat", json={"messages": _messages("private message")})

    assert response.status_code == 502
    assert "private message" not in response.text
    assert "private message" not in caplog.text
    assert "APIConnectionError" in caplog.text


def test_rate_limit_is_applied_per_client_ip() -> None:
    provider, client_mock = _mock_provider()
    with TestClient(create_app(provider=provider, rate_limit=1)) as client:
        first = client.post("/v1/chat", json={"messages": _messages()})
        second = client.post("/v1/chat", json={"messages": _messages()})

    assert first.status_code == 200
    assert second.status_code == 429
    assert second.json()["error"]["code"] == "rate_limited"
    client_mock.responses.create.assert_awaited_once()


def test_rate_limit_window_allows_requests_again_after_expiry() -> None:
    current_time = [0.0]
    limiter = SlidingWindowRateLimiter(max_requests=1, window_seconds=10, clock=lambda: current_time[0])

    assert limiter.allow("192.0.2.1") is True
    assert limiter.allow("192.0.2.1") is False
    current_time[0] = 10.0
    assert limiter.allow("192.0.2.1") is True
