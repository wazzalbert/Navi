from __future__ import annotations

import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock

from fastapi.testclient import TestClient
from openai import APIConnectionError

from app.main import MAX_MESSAGES, SlidingWindowRateLimiter, create_app


def _mock_client(*, output: str = "Halo, saya NAVI.", side_effect=None):
    responses = SimpleNamespace(
        create=AsyncMock(
            return_value=SimpleNamespace(output_text=output),
            side_effect=side_effect,
        )
    )
    return SimpleNamespace(responses=responses)


def _messages(text: str = "Halo") -> list[dict[str, str]]:
    return [{"role": "user", "content": text}]


def test_health_does_not_require_openai_key() -> None:
    with TestClient(create_app()) as client:
        response = client.get("/health")

    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_chat_calls_responses_api_and_returns_text() -> None:
    openai_client = _mock_client()
    with TestClient(create_app(openai_client=openai_client)) as client:
        response = client.post("/v1/chat", json={"messages": _messages()})

    assert response.status_code == 200
    assert response.json() == {"reply": "Halo, saya NAVI."}
    openai_client.responses.create.assert_awaited_once()
    call = openai_client.responses.create.await_args.kwargs
    assert call["input"] == _messages()
    assert call["max_output_tokens"] == 400
    assert call["store"] is False


def test_chat_rejects_too_many_messages_without_echoing_content() -> None:
    messages = [{"role": "user", "content": "private message"}] * (MAX_MESSAGES + 1)
    with TestClient(create_app(openai_client=_mock_client())) as client:
        response = client.post("/v1/chat", json={"messages": messages})

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_request"
    assert "private message" not in response.text


def test_chat_rejects_oversized_message() -> None:
    with TestClient(create_app(openai_client=_mock_client())) as client:
        response = client.post("/v1/chat", json={"messages": _messages("x" * 4_001)})

    assert response.status_code == 400


def test_chat_rejects_history_over_total_character_limit() -> None:
    messages = [
        {"role": "user" if index % 2 == 0 else "assistant", "content": "x" * 4_000}
        for index in range(5)
    ]
    with TestClient(create_app(openai_client=_mock_client())) as client:
        response = client.post("/v1/chat", json={"messages": messages})

    assert response.status_code == 400


def test_chat_requires_latest_message_to_be_from_user() -> None:
    messages = [
        {"role": "user", "content": "Halo"},
        {"role": "assistant", "content": "Hai"},
    ]
    with TestClient(create_app(openai_client=_mock_client())) as client:
        response = client.post("/v1/chat", json={"messages": messages})

    assert response.status_code == 400


def test_missing_key_returns_safe_configuration_error(monkeypatch) -> None:
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)
    with TestClient(create_app()) as client:
        response = client.post("/v1/chat", json={"messages": _messages()})

    assert response.status_code == 503
    assert response.json()["error"]["code"] == "backend_not_configured"


def test_provider_timeout_returns_gateway_timeout() -> None:
    openai_client = _mock_client(side_effect=asyncio.TimeoutError())
    with TestClient(create_app(openai_client=openai_client)) as client:
        response = client.post("/v1/chat", json={"messages": _messages()})

    assert response.status_code == 504
    assert response.json()["error"]["code"] == "provider_timeout"


def test_provider_failure_does_not_expose_exception_details(caplog) -> None:
    failure = APIConnectionError(request=None)
    openai_client = _mock_client(side_effect=failure)
    with TestClient(create_app(openai_client=openai_client)) as client:
        response = client.post("/v1/chat", json={"messages": _messages("private message")})

    assert response.status_code == 502
    assert "private message" not in response.text
    assert "private message" not in caplog.text


def test_rate_limit_is_applied_per_client_ip() -> None:
    openai_client = _mock_client()
    with TestClient(create_app(openai_client=openai_client, rate_limit=1)) as client:
        first = client.post("/v1/chat", json={"messages": _messages()})
        second = client.post("/v1/chat", json={"messages": _messages()})

    assert first.status_code == 200
    assert second.status_code == 429
    assert second.json()["error"]["code"] == "rate_limited"
    openai_client.responses.create.assert_awaited_once()


def test_rate_limit_window_allows_requests_again_after_expiry() -> None:
    current_time = [0.0]
    limiter = SlidingWindowRateLimiter(max_requests=1, window_seconds=10, clock=lambda: current_time[0])

    assert limiter.allow("192.0.2.1") is True
    assert limiter.allow("192.0.2.1") is False
    current_time[0] = 10.0
    assert limiter.allow("192.0.2.1") is True
