from __future__ import annotations

import asyncio
import importlib
import logging
import sys
import types
from collections import namedtuple
from collections.abc import AsyncIterator, Callable
from types import SimpleNamespace
from typing import Any

import pytest

import chaos_tracing
from chaos_tracing import (
    RequestTiming,
    RequestTimingOptions,
    bind_trace_context,
    current_request_timing,
    current_trace_context,
    reset_trace_context,
    resolve_inbound_trace_context,
    timing_stage,
)
from chaos_tracing.timing import bind_request_timing, reset_request_timing

TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736"
UPSTREAM_SPAN_ID = "00f067aa0ba902b7"


def _build_fake_grpc_module() -> types.ModuleType:
    """Build a minimal grpc/grpc.aio stub when optional grpcio is not installed."""
    fake_grpc = types.ModuleType("grpc")
    fake_aio = types.ModuleType("grpc.aio")

    class _BaseInterceptor:
        pass

    for cls_name in (
        "ServerInterceptor",
        "ServicerContext",
        "UnaryUnaryClientInterceptor",
        "UnaryStreamClientInterceptor",
        "StreamUnaryClientInterceptor",
        "StreamStreamClientInterceptor",
    ):
        setattr(fake_aio, cls_name, type(cls_name, (_BaseInterceptor,), {}))

    for cls_name in (
        "HandlerCallDetails",
        "RpcMethodHandler",
        "UnaryUnaryClientInterceptor",
        "UnaryStreamClientInterceptor",
        "StreamUnaryClientInterceptor",
        "StreamStreamClientInterceptor",
    ):
        setattr(fake_grpc, cls_name, type(cls_name, (_BaseInterceptor,), {}))

    fake_aio.ClientCallDetails = namedtuple(  # type: ignore[attr-defined]
        "ClientCallDetails",
        ["method", "timeout", "metadata", "credentials", "wait_for_ready"],
    )

    def _handler_factory(attr: str) -> Callable[..., Any]:
        def _make(
            behavior: Any,
            request_deserializer: Any = None,
            response_serializer: Any = None,
        ) -> Any:
            payload: dict[str, Any] = {
                "unary_unary": None,
                "unary_stream": None,
                "stream_unary": None,
                "stream_stream": None,
                "request_deserializer": request_deserializer,
                "response_serializer": response_serializer,
            }
            payload[attr] = behavior
            return SimpleNamespace(**payload)

        return _make

    fake_grpc.unary_unary_rpc_method_handler = _handler_factory("unary_unary")  # type: ignore[attr-defined]
    fake_grpc.unary_stream_rpc_method_handler = _handler_factory("unary_stream")  # type: ignore[attr-defined]
    fake_grpc.stream_unary_rpc_method_handler = _handler_factory("stream_unary")  # type: ignore[attr-defined]
    fake_grpc.stream_stream_rpc_method_handler = _handler_factory("stream_stream")  # type: ignore[attr-defined]
    fake_grpc.aio = fake_aio  # type: ignore[attr-defined]
    return fake_grpc


def _load_grpc_and_module(monkeypatch: pytest.MonkeyPatch) -> tuple[Any, Any]:
    """Return real grpc + chaos_tracing.grpc when installed, or exercise against stub grpc."""
    try:
        real_grpc = importlib.import_module("grpc")
        grpc_mod = importlib.import_module("chaos_tracing.grpc")
        return real_grpc, grpc_mod
    except ImportError:
        fake_grpc = _build_fake_grpc_module()
        monkeypatch.setitem(sys.modules, "grpc", fake_grpc)
        monkeypatch.setitem(sys.modules, "grpc.aio", fake_grpc.aio)
        sys.modules.pop("chaos_tracing.grpc", None)
        grpc_mod = importlib.import_module("chaos_tracing.grpc")
        return fake_grpc, grpc_mod


class FakeServicerContext:
    def __init__(self) -> None:
        self.initial_metadata: tuple[tuple[str, str], ...] = ()

    async def send_initial_metadata(self, metadata: Any) -> None:
        self.initial_metadata = tuple(metadata)


class StrictServicerContext(FakeServicerContext):
    """Mimics grpc.aio: initial metadata can only be sent once."""

    def __init__(self) -> None:
        super().__init__()
        self.sent_count = 0

    async def send_initial_metadata(self, metadata: Any) -> None:
        if self.sent_count:
            raise RuntimeError("initial metadata already sent")
        self.sent_count += 1
        await super().send_initial_metadata(metadata)


def test_import_chaos_tracing_succeeds_without_grpcio(monkeypatch: pytest.MonkeyPatch) -> None:
    saved_grpc = sys.modules.get("grpc")
    saved_grpc_aio = sys.modules.get("grpc.aio")
    saved_ct_grpc = sys.modules.get("chaos_tracing.grpc")
    try:
        monkeypatch.setitem(sys.modules, "grpc", None)
        monkeypatch.setitem(sys.modules, "grpc.aio", None)
        sys.modules.pop("chaos_tracing.grpc", None)
        reloaded = importlib.reload(chaos_tracing)
        assert reloaded.HAS_GRPC is False
        with pytest.raises(ImportError, match="chaos-tracing\\[grpc\\]"):
            reloaded.GrpcServerTraceInterceptor()
        with pytest.raises(ImportError, match="chaos-tracing\\[grpc\\]"):
            reloaded.GrpcClientTraceInterceptor()
    finally:
        if saved_grpc is not None:
            sys.modules["grpc"] = saved_grpc
        else:
            sys.modules.pop("grpc", None)
        if saved_grpc_aio is not None:
            sys.modules["grpc.aio"] = saved_grpc_aio
        else:
            sys.modules.pop("grpc.aio", None)
        if saved_ct_grpc is not None:
            sys.modules["chaos_tracing.grpc"] = saved_ct_grpc
        else:
            sys.modules.pop("chaos_tracing.grpc", None)
        importlib.reload(chaos_tracing)


def test_interceptor_binds_service_span_and_resets_context(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    grpc_lib, grpc_mod = _load_grpc_and_module(monkeypatch)
    observed_contexts: list[Any] = []

    async def service(request: Any, context: Any) -> Any:
        observed_contexts.append(current_trace_context())
        return request

    handler = grpc_lib.unary_unary_rpc_method_handler(service)

    async def continuation(details: Any) -> Any:
        return handler

    details = SimpleNamespace(
        invocation_metadata=(
            ("traceparent", f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),
        )
    )
    interceptor = grpc_mod.GrpcServerTraceInterceptor()

    async def _run() -> Any:
        wrapped_handler = await interceptor.intercept_service(continuation, details)
        fake_context = FakeServicerContext()
        response = await wrapped_handler.unary_unary("payload", fake_context)
        return response, fake_context

    response, fake_context = asyncio.run(_run())

    assert response == "payload"
    assert observed_contexts[0].trace_id == TRACE_ID
    assert observed_contexts[0].span_id != UPSTREAM_SPAN_ID
    assert observed_contexts[0].parent_span_id == UPSTREAM_SPAN_ID
    assert fake_context.initial_metadata == (("x-request-id", TRACE_ID),)
    assert current_trace_context() is None


def test_interceptor_binds_request_timing_and_logs_completed_call(
    caplog: pytest.LogCaptureFixture,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    grpc_lib, grpc_mod = _load_grpc_and_module(monkeypatch)
    caplog.set_level(logging.INFO, logger="chaos_tracing.grpc")
    observed_timing: list[Any] = []

    async def service(request: Any, context: Any) -> Any:
        observed_timing.append(current_request_timing())
        with timing_stage("clickhouse"):
            return request

    handler = grpc_lib.unary_unary_rpc_method_handler(service)

    async def continuation(details: Any) -> Any:
        return handler

    details = SimpleNamespace(
        invocation_metadata=(
            ("traceparent", f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),
        ),
        method="/test.Service/Get",
    )
    interceptor = grpc_mod.GrpcServerTraceInterceptor(
        request_timing=RequestTimingOptions(
            enabled=True,
            service_name="python-service",
            environment="test",
        )
    )

    async def _run() -> None:
        wrapped_handler = await interceptor.intercept_service(continuation, details)
        await wrapped_handler.unary_unary("payload", FakeServicerContext())

    asyncio.run(_run())

    assert observed_timing[0] is not None
    assert current_request_timing() is None
    assert "event=request_timing" in caplog.text
    assert f"trace_id={TRACE_ID}" in caplog.text
    assert "clickhouse" in caplog.text


def test_interceptor_requires_bind_and_reset_hooks_together(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _, grpc_mod = _load_grpc_and_module(monkeypatch)
    with pytest.raises(ValueError, match="configured together"):
        grpc_mod.GrpcServerTraceInterceptor(bind_context=lambda context: object())


def test_handler_can_send_its_own_initial_metadata(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    grpc_lib, grpc_mod = _load_grpc_and_module(monkeypatch)

    async def service(request: Any, context: Any) -> Any:
        await context.send_initial_metadata((("x-custom", "1"),))
        return request

    handler = grpc_lib.unary_unary_rpc_method_handler(service)

    async def continuation(details: Any) -> Any:
        return handler

    details = SimpleNamespace(
        invocation_metadata=(("traceparent", f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),)
    )
    fake_context = StrictServicerContext()

    async def _run() -> None:
        wrapped_handler = await grpc_mod.GrpcServerTraceInterceptor().intercept_service(
            continuation, details
        )
        await wrapped_handler.unary_unary("payload", fake_context)

    asyncio.run(_run())

    assert fake_context.sent_count == 1
    assert fake_context.initial_metadata == (("x-custom", "1"), ("x-request-id", TRACE_ID))


def test_streaming_handler_sends_request_id_before_first_response(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    grpc_lib, grpc_mod = _load_grpc_and_module(monkeypatch)

    async def service(request: Any, context: Any) -> AsyncIterator[str]:
        yield "first"
        yield "second"

    handler = grpc_lib.unary_stream_rpc_method_handler(service)

    async def continuation(details: Any) -> Any:
        return handler

    details = SimpleNamespace(invocation_metadata=())
    fake_context = StrictServicerContext()

    async def _run() -> list[str]:
        wrapped_handler = await grpc_mod.GrpcServerTraceInterceptor().intercept_service(
            continuation, details
        )
        return [
            response
            async for response in wrapped_handler.unary_stream("payload", fake_context)
        ]

    responses = asyncio.run(_run())

    assert responses == ["first", "second"]
    assert fake_context.sent_count == 1
    assert fake_context.initial_metadata[0][0] == "x-request-id"


def test_client_interceptor_injects_metadata_and_records_timing_sync_and_async(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    grpc_lib, grpc_mod = _load_grpc_and_module(monkeypatch)
    context = resolve_inbound_trace_context(
        {
            "traceparent": f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01",
            "baggage": "channel=miniapp",
            "x-tenant-id": "tenant-a",
            "x-user-id": "10001",
            "x-gray-tag": "canary",
        },
        trust_identity_headers=True,
        trust_gray_header=True,
    )
    trace_token = bind_trace_context(context)
    timing = RequestTiming()
    timing_token = bind_request_timing(timing)
    try:
        client_interceptor = grpc_mod.GrpcClientTraceInterceptor(stage_name="order_grpc")

        # 1. Async grpc.aio namedtuple ClientCallDetails (unary-unary)
        aio_details = grpc_lib.aio.ClientCallDetails(
            method="/order.OrderService/Get",
            timeout=3.0,
            metadata=(("authorization", "Bearer demo"), ("x-request-id", "caller-req-1")),
            credentials=None,
            wait_for_ready=False,
        )
        captured_async_meta: dict[str, str] = {}

        async def async_continuation(updated_details: Any, request: Any) -> str:
            captured_async_meta.update(dict(updated_details.metadata))
            return f"ok:{request}"

        async_result = asyncio.run(
            client_interceptor.intercept_unary_unary(async_continuation, aio_details, "req-1")
        )
        assert async_result == "ok:req-1"
        assert captured_async_meta["authorization"] == "Bearer demo"
        # overwrite=False preserves caller's explicit x-request-id while injecting traceparent & governance
        assert captured_async_meta["x-request-id"] == "caller-req-1"
        assert captured_async_meta["x-trace-id"] == TRACE_ID
        assert captured_async_meta["x-span-id"] != context.span_id
        assert captured_async_meta["traceparent"].startswith(f"00-{TRACE_ID}-")
        assert captured_async_meta["baggage"] == "channel=miniapp"
        assert captured_async_meta["x-tenant-id"] == "tenant-a"
        assert captured_async_meta["x-user-id"] == "10001"
        assert captured_async_meta["x-gray-tag"] == "canary"

        # 2. Sync channel SimpleNamespace details across stream/unary modes with overwrite=True
        overwriting_interceptor = grpc_mod.GrpcClientTraceInterceptor(
            overwrite=True,
            stage_name="order_grpc",
        )
        sync_details = SimpleNamespace(
            method="/order.OrderService/Stream",
            metadata=(("x-request-id", "old-req"),),
        )
        captured_sync_meta: dict[str, str] = {}

        def sync_continuation(updated_details: Any, request_iter: Any) -> list[str]:
            captured_sync_meta.update(dict(updated_details.metadata))
            return list(request_iter)

        sync_result = overwriting_interceptor.intercept_stream_stream(
            sync_continuation,
            sync_details,
            iter(["a", "b"]),
        )
        assert sync_result == ["a", "b"]
        assert captured_sync_meta["x-request-id"] == context.request_id
        assert captured_sync_meta["x-tenant-id"] == "tenant-a"

        assert timing.snapshot().stage_counts["order_grpc"] == 2
    finally:
        reset_request_timing(timing_token)
        reset_trace_context(trace_token)


class WritableServicerContext(StrictServicerContext):
    """Mimics grpc.aio reader/writer API: the first write implicitly sends initial metadata."""

    def __init__(self) -> None:
        super().__init__()
        self.written: list[str] = []

    async def write(self, message: str) -> None:
        if not self.sent_count:
            await self.send_initial_metadata(())
        self.written.append(message)


def test_streaming_handler_using_context_write_is_supported(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    grpc_lib, grpc_mod = _load_grpc_and_module(monkeypatch)
    observed: list[Any] = []

    async def service(request: Any, context: Any) -> None:
        observed.append(current_trace_context())
        await context.write("first")
        await context.write("second")

    handler = grpc_lib.unary_stream_rpc_method_handler(service)

    async def continuation(details: Any) -> Any:
        return handler

    details = SimpleNamespace(
        invocation_metadata=(("traceparent", f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),)
    )
    fake_context = WritableServicerContext()

    async def _run() -> None:
        wrapped_handler = await grpc_mod.GrpcServerTraceInterceptor().intercept_service(
            continuation, details
        )
        await wrapped_handler.unary_stream("payload", fake_context)

    asyncio.run(_run())

    assert observed[0].trace_id == TRACE_ID
    assert fake_context.written == ["first", "second"]
    assert fake_context.sent_count == 1
    assert fake_context.initial_metadata == (("x-request-id", TRACE_ID),)
    assert current_trace_context() is None


def test_sync_handlers_are_wrapped_without_awaiting(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    grpc_lib, grpc_mod = _load_grpc_and_module(monkeypatch)
    observed: list[Any] = []

    def unary(request: Any, context: Any) -> Any:
        observed.append(current_trace_context())
        return request

    def streaming(request: Any, context: Any) -> Any:
        observed.append(current_trace_context())
        yield "a"
        yield "b"

    details = SimpleNamespace(
        invocation_metadata=(("traceparent", f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),)
    )
    interceptor = grpc_mod.GrpcServerTraceInterceptor()

    async def _wrap(handler: Any) -> Any:
        async def continuation(_: Any) -> Any:
            return handler

        return await interceptor.intercept_service(continuation, details)

    unary_handler = asyncio.run(_wrap(grpc_lib.unary_unary_rpc_method_handler(unary)))
    stream_handler = asyncio.run(_wrap(grpc_lib.unary_stream_rpc_method_handler(streaming)))

    assert unary_handler.unary_unary("payload", FakeServicerContext()) == "payload"
    assert list(stream_handler.unary_stream("payload", FakeServicerContext())) == ["a", "b"]
    assert [context.trace_id for context in observed] == [TRACE_ID, TRACE_ID]
    assert current_trace_context() is None


def test_server_logs_aborted_status_code_instead_of_exception_name(
    caplog: pytest.LogCaptureFixture,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _, grpc_mod = _load_grpc_and_module(monkeypatch)
    caplog.set_level(logging.INFO, logger="chaos_tracing.grpc")
    interceptor = grpc_mod.GrpcServerTraceInterceptor()

    class UnknownContext:
        def code(self) -> Any:
            return SimpleNamespace(name="UNKNOWN")

    interceptor._log_request_timing("/svc/Get", UnknownContext(), RequestTiming(), None)

    assert "status=UNKNOWN" in caplog.text
    assert caplog.records[-1].levelno == logging.WARNING


def test_client_timing_waits_for_call_completion(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _, grpc_mod = _load_grpc_and_module(monkeypatch)
    timing = RequestTiming()
    timing_token = bind_request_timing(timing)
    try:
        interceptor = grpc_mod.GrpcClientTraceInterceptor(stage_name="downstream")

        class InFlightCall:
            def __init__(self) -> None:
                self.callbacks: list[Callable[..., Any]] = []

            def add_done_callback(self, callback: Callable[..., Any]) -> None:
                self.callbacks.append(callback)

            def finish(self) -> None:
                for callback in self.callbacks:
                    callback(self)

        call = InFlightCall()

        async def aio_continuation(details: Any, request: Any) -> InFlightCall:
            return call

        details = SimpleNamespace(method="/svc/Get", metadata=None)
        returned = asyncio.run(interceptor.intercept_unary_unary(aio_continuation, details, "req"))

        assert returned is call
        assert "downstream" not in timing.snapshot().stage_counts
        call.finish()
        call.finish()
        assert timing.snapshot().stage_counts["downstream"] == 1
    finally:
        reset_request_timing(timing_token)
