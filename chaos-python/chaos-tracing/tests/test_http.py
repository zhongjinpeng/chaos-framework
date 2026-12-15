"""Tests for the HTTP trace propagation middlewares and client hooks."""

from __future__ import annotations

import asyncio
import contextlib
import logging
from collections.abc import Iterator
from typing import Any

import pytest

from chaos_tracing import (
    RequestTimingOptions,
    TraceContextASGIMiddleware,
    TraceContextWSGIMiddleware,
    async_httpx_request_hook,
    build_async_httpx_event_hooks,
    build_httpx_event_hooks,
    build_outgoing_headers,
    current_request_timing,
    current_trace_context,
    httpx_request_hook,
    inject_outgoing_headers,
    timing_stage,
    trace_async_client_call,
    trace_outbound_http,
)

TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-a1b2c3d4e5f60718-01"


class _DummyRequest:
    def __init__(
        self,
        headers: dict[str, str] | None = None,
        *,
        with_extensions: bool = True,
    ) -> None:
        self.headers: dict[str, str] = {} if headers is None else headers
        if with_extensions:
            self.extensions: dict[str, Any] = {}


class _DummyResponse:
    def __init__(self, request: _DummyRequest) -> None:
        self.request = request


def _asgi_scope(headers: list[tuple[bytes, bytes]]) -> dict[str, Any]:
    return {"type": "http", "method": "GET", "path": "/orders", "headers": headers}


def _run_asgi(app: Any, scope: dict[str, Any]) -> list[dict[str, Any]]:
    sent: list[dict[str, Any]] = []

    async def receive() -> dict[str, Any]:
        return {"type": "http.request"}

    async def send(message: dict[str, Any]) -> None:
        sent.append(message)

    asyncio.run(app(scope, receive, send))
    return sent


def test_asgi_middleware_adopts_inbound_traceparent_and_governance_headers(
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.INFO, logger="chaos_tracing.http")
    seen: dict[str, str] = {}

    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        context = current_trace_context()
        assert context is not None
        assert current_request_timing() is not None
        with timing_stage("postgres"):
            seen["trace_id"] = context.trace_id
            seen["parent_span_id"] = context.parent_span_id
            seen["tenant_id"] = context.tenant_id
            seen["user_id"] = context.user_id
            seen["gray_tag"] = context.gray_tag
        await send({"type": "http.response.start", "status": 200, "headers": []})
        await send({"type": "http.response.body", "body": b"{}"})

    _run_asgi(
        TraceContextASGIMiddleware(
            app,
            request_timing=RequestTimingOptions(
                enabled=True, service_name="py-api", environment="test"
            ),
            trust_identity_headers=True,
            trust_gray_header=True,
        ),
        _asgi_scope(
            [
                (b"traceparent", TRACEPARENT.encode()),
                (b"x-tenant-id", b"tenant-a"),
                (b"x-user-id", b"10001"),
                (b"x-gray-tag", b"v2"),
            ]
        ),
    )

    assert seen["trace_id"] == "4bf92f3577b34da6a3ce929d0e0e4736"
    assert seen["parent_span_id"] == "a1b2c3d4e5f60718"
    assert seen["tenant_id"] == "tenant-a"
    assert seen["user_id"] == "10001"
    assert seen["gray_tag"] == "v2"
    assert "event=request_timing" in caplog.text
    assert "protocol=http" in caplog.text
    assert "operation=GET /orders" in caplog.text
    assert "postgres" in caplog.text


def test_asgi_middleware_generates_trace_when_absent() -> None:
    seen: dict[str, str] = {}

    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        context = current_trace_context()
        assert context is not None
        seen["trace_id"] = context.trace_id
        await send({"type": "http.response.start", "status": 200, "headers": []})

    _run_asgi(TraceContextASGIMiddleware(app), _asgi_scope([]))

    assert len(seen["trace_id"]) == 32


def test_asgi_middleware_echoes_trace_id_without_exposing_internal_span_id() -> None:
    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        await send(
            {
                "type": "http.response.start",
                "status": 200,
                "headers": [(b"x-span-id", b"internal-should-strip")],
            }
        )

    sent = _run_asgi(
        TraceContextASGIMiddleware(app),
        _asgi_scope([(b"traceparent", TRACEPARENT.encode())]),
    )

    headers = dict(sent[0]["headers"])
    assert headers[b"x-trace-id"] == b"4bf92f3577b34da6a3ce929d0e0e4736"
    assert b"x-span-id" not in headers
    assert current_trace_context() is None


def test_asgi_middleware_passes_through_non_http_scopes() -> None:
    called: list[str] = []

    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        called.append(scope["type"])

    async def receive() -> dict[str, Any]:
        return {"type": "lifespan.startup"}

    async def send(message: dict[str, Any]) -> None:
        return None

    asyncio.run(TraceContextASGIMiddleware(app)({"type": "lifespan"}, receive, send))

    assert called == ["lifespan"]


def test_asgi_middleware_clears_context_on_error() -> None:
    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        raise RuntimeError("boom")

    with contextlib.suppress(RuntimeError):
        _run_asgi(TraceContextASGIMiddleware(app), _asgi_scope([]))

    assert current_trace_context() is None
    assert current_request_timing() is None


def test_wsgi_middleware_binds_echoes_and_hides_span_id(
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.INFO, logger="chaos_tracing.http")
    captured: dict[str, Any] = {}

    def app(environ: dict[str, Any], start_response: Any) -> list[bytes]:
        context = current_trace_context()
        assert context is not None
        with timing_stage("redis"):
            captured["trace_id"] = context.trace_id
            captured["tenant_id"] = context.tenant_id
        start_response(
            "200 OK",
            [("Content-Type", "application/json"), ("X-Span-Id", "internal")],
        )
        return [b"{}"]

    def start_response(status: str, headers: list[tuple[str, str]]) -> None:
        captured["headers"] = {k.lower(): v for k, v in headers}

    body = TraceContextWSGIMiddleware(app, trust_identity_headers=True)(
        {
            "REQUEST_METHOD": "GET",
            "PATH_INFO": "/customers",
            "HTTP_TRACEPARENT": TRACEPARENT,
            "HTTP_X_TENANT_ID": "tenant-crm",
        },
        start_response,
    )

    assert list(body) == [b"{}"]
    assert captured["trace_id"] == "4bf92f3577b34da6a3ce929d0e0e4736"
    assert captured["tenant_id"] == "tenant-crm"
    assert captured["headers"]["x-trace-id"] == "4bf92f3577b34da6a3ce929d0e0e4736"
    assert "x-span-id" not in captured["headers"]
    assert current_trace_context() is None
    assert current_request_timing() is None
    assert "operation=GET /customers" in caplog.text
    assert "redis" in caplog.text


def test_wsgi_middleware_streams_lazily_without_materializing_and_resets_on_close() -> None:
    events: list[str] = []

    class ClosableSSEStream(Iterator[bytes]):
        def __init__(self) -> None:
            self._step = 0

        def __iter__(self) -> Iterator[bytes]:
            return self

        def __next__(self) -> bytes:
            context = current_trace_context()
            assert context is not None
            self._step += 1
            if self._step == 1:
                events.append(f"chunk1:{context.trace_id}")
                return b"data: one\n\n"
            if self._step == 2:
                events.append(f"chunk2:{context.trace_id}")
                return b"data: two\n\n"
            raise StopIteration

        def close(self) -> None:
            events.append("stream_closed")

    def app(environ: dict[str, Any], start_response: Any) -> Iterator[bytes]:
        start_response("200 OK", [("Content-Type", "text/event-stream")])
        return ClosableSSEStream()

    response = TraceContextWSGIMiddleware(app)(
        {"HTTP_TRACEPARENT": TRACEPARENT},
        lambda status, headers: None,
    )

    # Returning from middleware must NOT eagerly consume chunks via list(...).
    assert events == []
    iterator = iter(response)
    first_chunk = next(iterator)
    assert first_chunk == b"data: one\n\n"
    assert events == ["chunk1:4bf92f3577b34da6a3ce929d0e0e4736"]
    assert current_trace_context() is not None

    # Early client disconnect calls close() per PEP 3333.
    close_fn = getattr(response, "close", None)
    assert callable(close_fn)
    close_fn()
    assert "stream_closed" in events
    assert current_trace_context() is None
    assert current_request_timing() is None


def test_build_outgoing_headers_and_client_hooks_propagate_and_fallback() -> None:
    # Unbound background call generates valid trace headers automatically.
    bg_request = _DummyRequest()
    httpx_request_hook(bg_request)
    assert bg_request.headers["traceparent"].startswith("00-")
    assert len(bg_request.headers["x-trace-id"]) == 32

    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        headers = build_outgoing_headers()
        assert headers["traceparent"].startswith("00-4bf92f3577b34da6a3ce929d0e0e4736-")
        assert headers["x-tenant-id"] == "tenant-a"
        assert headers["x-user-id"] == "u-1"
        assert headers["x-gray-tag"] == "canary"

        req = _DummyRequest({"x-request-id": "caller-preserved"})
        inject_outgoing_headers(req.headers, overwrite=False)
        assert req.headers["x-request-id"] == "caller-preserved"
        assert req.headers["x-tenant-id"] == "tenant-a"

        async_req = _DummyRequest()
        await async_httpx_request_hook(async_req)
        assert async_req.headers["x-gray-tag"] == "canary"
        await send({"type": "http.response.start", "status": 200, "headers": []})

    _run_asgi(
        TraceContextASGIMiddleware(app, trust_identity_headers=True, trust_gray_header=True),
        _asgi_scope(
            [
                (b"traceparent", TRACEPARENT.encode()),
                (b"x-tenant-id", b"tenant-a"),
                (b"x-user-id", b"u-1"),
                (b"x-gray-tag", b"canary"),
            ]
        ),
    )


def test_downstream_http_timing_hooks_and_generic_async_client_helpers() -> None:
    captured_stages: dict[str, int] = {}

    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        # 1. Sync httpx event hooks (using WeakKeyDictionary fallback without .extensions)
        sync_hooks = build_httpx_event_hooks("sync_order_api")
        sync_req = _DummyRequest(with_extensions=False)
        for req_hook in sync_hooks["request"]:
            req_hook(sync_req)
        for resp_hook in sync_hooks["response"]:
            resp_hook(_DummyResponse(sync_req))

        # 2. Async httpx event hooks (using .extensions dict)
        async_hooks = build_async_httpx_event_hooks("async_crm_api")
        async_req = _DummyRequest(with_extensions=True)
        for async_req_hook in async_hooks["request"]:
            await async_req_hook(async_req)
        for async_resp_hook in async_hooks["response"]:
            await async_resp_hook(_DummyResponse(async_req))

        # 3. Generic async context manager + functional wrapper
        async with trace_outbound_http("aiohttp_mall", {"X-Custom": "1"}) as outbound_headers:
            assert outbound_headers["X-Custom"] == "1"
            assert outbound_headers["x-tenant-id"] == "tenant-a"

        async def _call(prepared: dict[str, str]) -> str:
            return prepared["x-trace-id"]

        returned_trace = await trace_async_client_call(_call, stage_name="sdk_inventory")
        assert returned_trace == "4bf92f3577b34da6a3ce929d0e0e4736"

        timing = current_request_timing()
        assert timing is not None
        captured_stages.update(timing.snapshot().stage_counts)
        await send({"type": "http.response.start", "status": 200, "headers": []})

    _run_asgi(
        TraceContextASGIMiddleware(app, trust_identity_headers=True, trust_gray_header=True),
        _asgi_scope(
            [
                (b"traceparent", TRACEPARENT.encode()),
                (b"x-tenant-id", b"tenant-a"),
            ]
        ),
    )

    assert captured_stages == {
        "aiohttp_mall": 1,
        "async_crm_api": 1,
        "sdk_inventory": 1,
        "sync_order_api": 1,
    }


def test_asgi_middleware_ignores_identity_headers_by_default() -> None:
    seen: dict[str, str] = {}

    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        context = current_trace_context()
        assert context is not None
        seen["tenant_id"] = context.tenant_id
        await send({"type": "http.response.start", "status": 200, "headers": []})
        await send({"type": "http.response.body", "body": b"{}"})

    _run_asgi(
        TraceContextASGIMiddleware(app),
        _asgi_scope([(b"x-tenant-id", b"tenant-a"), (b"x-user-id", b"10001")]),
    )

    assert seen["tenant_id"] == ""


def test_asgi_middleware_binds_context_for_websocket_connections() -> None:
    seen: dict[str, str] = {}

    async def app(scope: dict[str, Any], receive: Any, send: Any) -> None:
        context = current_trace_context()
        assert context is not None
        seen["trace_id"] = context.trace_id
        await send({"type": "websocket.close"})

    scope = {
        "type": "websocket",
        "path": "/ws",
        "headers": [(b"traceparent", TRACEPARENT.encode())],
    }
    _run_asgi(TraceContextASGIMiddleware(app), scope)

    assert seen["trace_id"] == "4bf92f3577b34da6a3ce929d0e0e4736"
    assert current_trace_context() is None


def test_wsgi_middleware_keeps_file_wrapper_and_closes_it() -> None:
    events: list[str] = []

    class FileWrapper:
        def __init__(self, chunks: list[bytes]) -> None:
            self._chunks = iter(chunks)

        def __iter__(self) -> FileWrapper:
            return self

        def __next__(self) -> bytes:
            return next(self._chunks)

        def close(self) -> None:
            events.append(f"closed:{current_trace_context() is not None}")

    def app(environ: dict[str, Any], start_response: Any) -> Any:
        start_response("200 OK", [])
        return environ["wsgi.file_wrapper"]([b"a", b"b"])

    environ = {"REQUEST_METHOD": "GET", "PATH_INFO": "/file", "wsgi.file_wrapper": FileWrapper}
    body = TraceContextWSGIMiddleware(app)(environ, lambda status, headers: None)

    assert isinstance(body, FileWrapper)
    assert list(body) == [b"a", b"b"]
    body.close()
    assert events == ["closed:True"]
    assert current_trace_context() is None


def test_wsgi_response_exposes_length_of_list_bodies() -> None:
    def app(environ: dict[str, Any], start_response: Any) -> list[bytes]:
        start_response("200 OK", [])
        return [b"{}"]

    body = TraceContextWSGIMiddleware(app)({"REQUEST_METHOD": "GET"}, lambda status, headers: None)

    assert len(body) == 1  # type: ignore[arg-type]
    assert list(body) == [b"{}"]
