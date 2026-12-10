"""Sync and async gRPC server and client tracing interceptors."""

from __future__ import annotations

import inspect
import logging
import time
import threading
from collections.abc import AsyncIterator, Awaitable, Callable, Iterable, Iterator
from contextlib import contextmanager
from typing import Any

import grpc

from chaos_tracing.context import (
    REQUEST_ID_HEADER,
    TraceContext,
    bind_trace_context,
    build_outgoing_metadata,
    current_trace_context,
    reset_trace_context,
    resolve_inbound_trace_context,
)
from chaos_tracing.timing import (
    RequestTiming,
    RequestTimingOptions,
    bind_request_timing,
    current_request_timing,
    reset_request_timing,
)

logger = logging.getLogger(__name__)

_SLOW_REQUEST_THRESHOLD_MS = 1000.0

BindContextHook = Callable[[TraceContext], object]
ResetContextHook = Callable[[object], None]


class _RequestIdMetadataContext:
    """ServicerContext proxy that merges the request id into initial metadata.

    gRPC allows initial metadata to be sent only once. Sending it eagerly before the
    handler runs breaks handlers that call ``send_initial_metadata`` themselves. This
    proxy merges the request id into the handler's own call, or sends it lazily before
    the first response.
    """

    def __init__(self, delegate: grpc.aio.ServicerContext, request_id: str) -> None:
        self._delegate = delegate
        self._request_id = request_id
        self._initial_metadata_sent = False

    def __getattr__(self, name: str) -> Any:
        return getattr(self._delegate, name)

    async def send_initial_metadata(self, initial_metadata: Iterable[tuple[str, str]] | None) -> None:
        merged = tuple(initial_metadata or ())
        if self._request_id and not any(str(key).lower() == REQUEST_ID_HEADER for key, _ in merged):
            merged = (*merged, (REQUEST_ID_HEADER, self._request_id))
        self._initial_metadata_sent = True
        await self._delegate.send_initial_metadata(merged)

    async def ensure_initial_metadata_sent(self) -> None:
        if self._initial_metadata_sent or not self._request_id:
            return
        await self.send_initial_metadata(())

    async def write(self, message: Any) -> None:
        """Reader/writer API: the first ``write`` implicitly sends initial metadata, so merge first."""
        await self.ensure_initial_metadata_sent()
        self._initial_metadata_sent = True
        await self._delegate.write(message)


class _ClientCallDetailsProxy:
    """Fallback ClientCallDetails wrapper when the incoming details object has no ``_replace``."""

    def __init__(self, delegate: Any, metadata: tuple[tuple[str, Any], ...]) -> None:
        self._delegate = delegate
        self.metadata = metadata
        self.method = getattr(delegate, "method", "")
        self.timeout = getattr(delegate, "timeout", None)
        self.credentials = getattr(delegate, "credentials", None)
        self.wait_for_ready = getattr(delegate, "wait_for_ready", None)
        self.compression = getattr(delegate, "compression", None)

    def __getattr__(self, name: str) -> Any:
        return getattr(self._delegate, name)


class GrpcClientTraceInterceptor(
    grpc.aio.UnaryUnaryClientInterceptor,
    grpc.aio.UnaryStreamClientInterceptor,
    grpc.aio.StreamUnaryClientInterceptor,
    grpc.aio.StreamStreamClientInterceptor,
    grpc.UnaryUnaryClientInterceptor,
    grpc.UnaryStreamClientInterceptor,
    grpc.StreamUnaryClientInterceptor,
    grpc.StreamStreamClientInterceptor,
):
    """Outbound gRPC client interceptor injecting W3C trace and governance metadata.

    Compatible with both ``grpc.aio`` async channels and synchronous ``grpc.intercept_channel``,
    covering unary-unary, unary-stream, stream-unary, and stream-stream RPC modes.
    """

    def __init__(
        self,
        *,
        strict: bool = False,
        overwrite: bool = False,
        stage_name: str = "grpc_client",
        record_timing: bool = True,
    ) -> None:
        self._strict = strict
        self._overwrite = overwrite
        self._stage_name = stage_name
        self._record_timing = record_timing

    def intercept_unary_unary(
        self,
        continuation: Callable[..., Any],
        client_call_details: Any,
        request: Any,
    ) -> Any:
        updated_details = self._inject_metadata(client_call_details)
        return self._invoke_with_timing(continuation, updated_details, request)

    def intercept_unary_stream(
        self,
        continuation: Callable[..., Any],
        client_call_details: Any,
        request: Any,
    ) -> Any:
        updated_details = self._inject_metadata(client_call_details)
        return self._invoke_with_timing(continuation, updated_details, request)

    def intercept_stream_unary(
        self,
        continuation: Callable[..., Any],
        client_call_details: Any,
        request_iterator: Any,
    ) -> Any:
        updated_details = self._inject_metadata(client_call_details)
        return self._invoke_with_timing(continuation, updated_details, request_iterator)

    def intercept_stream_stream(
        self,
        continuation: Callable[..., Any],
        client_call_details: Any,
        request_iterator: Any,
    ) -> Any:
        updated_details = self._inject_metadata(client_call_details)
        return self._invoke_with_timing(continuation, updated_details, request_iterator)

    def _inject_metadata(self, client_call_details: Any) -> Any:
        existing_raw: Iterable[tuple[str, Any]] = getattr(client_call_details, "metadata", None) or ()
        existing = list(existing_raw)
        outgoing = build_outgoing_metadata(strict=self._strict)
        if self._overwrite:
            outgoing_keys = {name.lower() for name, _ in outgoing}
            merged: tuple[tuple[str, Any], ...] = (
                *(item for item in existing if str(item[0]).lower() not in outgoing_keys),
                *outgoing,
            )
        else:
            existing_keys = {str(name).lower() for name, _ in existing}
            merged = (
                *existing,
                *((name, value) for name, value in outgoing if name.lower() not in existing_keys),
            )
        replace_fn = getattr(client_call_details, "_replace", None)
        if callable(replace_fn):
            return replace_fn(metadata=merged)
        return _ClientCallDetailsProxy(client_call_details, merged)

    def _invoke_with_timing(
        self,
        continuation: Callable[..., Any],
        details: Any,
        payload: Any,
    ) -> Any:
        """Record the stage when the RPC finishes, not when the call object is created.

        ``grpc.aio`` continuations resolve to an in-flight call and sync ``future()`` /
        streaming continuations return before the RPC ends, so the duration is recorded from
        the call's ``add_done_callback``. Results without it are treated as already finished.
        """
        timing = current_request_timing() if self._record_timing else None
        recorder = _StageRecorder(timing, self._stage_name)
        try:
            result = continuation(details, payload)
        except BaseException:
            recorder.record()
            raise
        if inspect.isawaitable(result):
            return self._await_call(result, recorder)
        _record_on_completion(result, recorder)
        return result

    @staticmethod
    async def _await_call(awaitable: Awaitable[Any], recorder: _StageRecorder) -> Any:
        try:
            call = await awaitable
        except BaseException:
            recorder.record()
            raise
        _record_on_completion(call, recorder)
        return call


class _StageRecorder:
    """Record one client stage exactly once, whichever completion path fires first."""

    def __init__(self, timing: RequestTiming | None, stage: str) -> None:
        self._timing = timing
        self._stage = stage
        self._started_at_ns = time.perf_counter_ns()
        self._recorded = False
        self._lock = threading.Lock()

    def record(self, *_: Any) -> None:
        if self._timing is None or not self._stage:
            return
        with self._lock:
            if self._recorded:
                return
            self._recorded = True
        self._timing.record(self._stage, time.perf_counter_ns() - self._started_at_ns)


def _record_on_completion(call: Any, recorder: _StageRecorder) -> None:
    add_done_callback = getattr(call, "add_done_callback", None)
    if not callable(add_done_callback):
        recorder.record()
        return
    try:
        add_done_callback(recorder.record)
    except Exception:  # a call that cannot register callbacks is treated as finished
        recorder.record()


class GrpcServerTraceInterceptor(grpc.aio.ServerInterceptor):
    """Create an independent service Span for every inbound gRPC call."""

    def __init__(
        self,
        bind_context: BindContextHook | None = None,
        reset_context: ResetContextHook | None = None,
        expose_request_id: bool = True,
        request_timing: RequestTimingOptions | None = None,
        *,
        trust_identity_headers: bool = False,
        trust_gray_header: bool = False,
    ) -> None:
        if (bind_context is None) != (reset_context is None):
            raise ValueError("bind_context and reset_context must be configured together")
        self._bind_context = bind_context
        self._reset_context = reset_context
        self._expose_request_id = expose_request_id
        self._request_timing = request_timing or RequestTimingOptions()
        self._trust_identity_headers = trust_identity_headers
        self._trust_gray_header = trust_gray_header

    async def intercept_service(
        self,
        continuation: Callable[..., Awaitable[grpc.RpcMethodHandler | None]],
        handler_call_details: grpc.HandlerCallDetails,
    ) -> grpc.RpcMethodHandler | None:
        handler = await continuation(handler_call_details)
        if handler is None:
            return None

        trace_context = resolve_inbound_trace_context(
            handler_call_details.invocation_metadata or (),
            trust_identity_headers=self._trust_identity_headers,
            trust_gray_header=self._trust_gray_header,
        )
        operation = getattr(handler_call_details, "method", "") or "unknown"
        if handler.unary_unary:
            return grpc.unary_unary_rpc_method_handler(
                self._wrap_unary_unary(handler.unary_unary, trace_context, operation),
                request_deserializer=handler.request_deserializer,
                response_serializer=handler.response_serializer,
            )
        if handler.unary_stream:
            return grpc.unary_stream_rpc_method_handler(
                self._wrap_unary_stream(handler.unary_stream, trace_context, operation),
                request_deserializer=handler.request_deserializer,
                response_serializer=handler.response_serializer,
            )
        if handler.stream_unary:
            return grpc.stream_unary_rpc_method_handler(
                self._wrap_stream_unary(handler.stream_unary, trace_context, operation),
                request_deserializer=handler.request_deserializer,
                response_serializer=handler.response_serializer,
            )
        if handler.stream_stream:
            return grpc.stream_stream_rpc_method_handler(
                self._wrap_stream_stream(handler.stream_stream, trace_context, operation),
                request_deserializer=handler.request_deserializer,
                response_serializer=handler.response_serializer,
            )
        return handler

    def _wrap_unary_unary(
        self,
        handler: Callable[..., Any],
        trace_context: TraceContext,
        operation: str,
    ) -> Callable[..., Any]:
        return self._wrap_single_response(handler, trace_context, operation)

    def _wrap_stream_unary(
        self,
        handler: Callable[..., Any],
        trace_context: TraceContext,
        operation: str,
    ) -> Callable[..., Any]:
        return self._wrap_single_response(handler, trace_context, operation)

    def _wrap_unary_stream(
        self,
        handler: Callable[..., Any],
        trace_context: TraceContext,
        operation: str,
    ) -> Callable[..., Any]:
        return self._wrap_streaming_response(handler, trace_context, operation)

    def _wrap_stream_stream(
        self,
        handler: Callable[..., Any],
        trace_context: TraceContext,
        operation: str,
    ) -> Callable[..., Any]:
        return self._wrap_streaming_response(handler, trace_context, operation)

    def _wrap_single_response(
        self,
        handler: Callable[..., Any],
        trace_context: TraceContext,
        operation: str,
    ) -> Callable[..., Any]:
        """Wrap a unary-response handler: ``async def`` or a sync function (``migration_thread_pool``)."""
        if not inspect.iscoroutinefunction(handler):
            # Sync handlers run on a worker thread: bind the context there; the request id is
            # not added to initial metadata because the sync servicer API cannot await it.
            def wrapped_sync(request: Any, context: Any) -> Any:
                with self._bound_request(trace_context, operation, context):
                    return handler(request, context)

            return wrapped_sync

        async def wrapped(request: Any, context: grpc.aio.ServicerContext) -> Any:
            metadata_context = self._metadata_context(context, trace_context)
            with self._bound_request(trace_context, operation, context):
                response = await handler(request, metadata_context)
                await metadata_context.ensure_initial_metadata_sent()
                return response

        return wrapped

    def _wrap_streaming_response(
        self,
        handler: Callable[..., Any],
        trace_context: TraceContext,
        operation: str,
    ) -> Callable[..., Any]:
        """Wrap a streaming-response handler of any kind grpc.aio accepts.

        Async generators are re-yielded; ``async def`` handlers using ``await context.write()``
        are awaited with a context proxy that merges the request id before the first write;
        sync generators / functions (``migration_thread_pool``) are bound on their worker thread.
        """
        if inspect.isasyncgenfunction(handler):

            async def wrapped_generator(
                request: Any,
                context: grpc.aio.ServicerContext,
            ) -> AsyncIterator[Any]:
                metadata_context = self._metadata_context(context, trace_context)
                with self._bound_request(trace_context, operation, context):
                    async for response in handler(request, metadata_context):
                        await metadata_context.ensure_initial_metadata_sent()
                        yield response
                    await metadata_context.ensure_initial_metadata_sent()

            return wrapped_generator

        if inspect.iscoroutinefunction(handler):

            async def wrapped_writer(request: Any, context: grpc.aio.ServicerContext) -> Any:
                metadata_context = self._metadata_context(context, trace_context)
                with self._bound_request(trace_context, operation, context):
                    result = await handler(request, metadata_context)
                    await metadata_context.ensure_initial_metadata_sent()
                    return result

            return wrapped_writer

        def wrapped_sync(request: Any, context: Any) -> Iterator[Any]:
            with self._bound_request(trace_context, operation, context):
                result = handler(request, context)
                if result is not None:
                    yield from result

        return wrapped_sync

    def _metadata_context(
        self,
        context: grpc.aio.ServicerContext,
        trace_context: TraceContext,
    ) -> _RequestIdMetadataContext:
        request_id = trace_context.request_id if self._expose_request_id else ""
        return _RequestIdMetadataContext(context, request_id)

    @contextmanager
    def _bound_context(self, trace_context: TraceContext) -> Iterator[None]:
        trace_token = bind_trace_context(trace_context)
        hook_token: object | None = None
        try:
            if self._bind_context is not None:
                hook_token = self._bind_context(trace_context)
            yield
        finally:
            try:
                if self._reset_context is not None and hook_token is not None:
                    self._reset_context(hook_token)
            finally:
                reset_trace_context(trace_token)

    @contextmanager
    def _bound_request(
        self,
        trace_context: TraceContext,
        operation: str,
        grpc_context: grpc.aio.ServicerContext,
    ) -> Iterator[None]:
        with self._bound_context(trace_context):
            if not self._timing_enabled():
                yield
                return

            timing = RequestTiming()
            timing_token = bind_request_timing(timing)
            failure: BaseException | None = None
            try:
                yield
            except BaseException as exc:
                failure = exc
                raise
            finally:
                try:
                    self._log_request_timing(operation, grpc_context, timing, failure)
                finally:
                    reset_request_timing(timing_token)

    def _timing_enabled(self) -> bool:
        return self._request_timing.enabled

    def _log_request_timing(
        self,
        operation: str,
        grpc_context: grpc.aio.ServicerContext,
        timing: RequestTiming,
        failure: BaseException | None,
    ) -> None:
        snapshot = timing.snapshot()
        trace_context = current_trace_context()
        trace_id = trace_context.trace_id if trace_context is not None else ""
        request_id = trace_context.request_id if trace_context is not None else ""
        status = self._status_name(grpc_context, failure)
        failed = status != "OK"
        slow = snapshot.total_ms >= _SLOW_REQUEST_THRESHOLD_MS
        message = (
            "event=request_timing env=%s service=%s protocol=grpc operation=%s "
            "status=%s trace_id=%s request_id=%s total_ms=%s stages=%s counts=%s "
            "slow=%s slowest_stage=%s"
        )
        arguments = (
            self._request_timing.environment,
            self._request_timing.service_name,
            operation,
            status,
            trace_id,
            request_id,
            snapshot.total_ms,
            snapshot.stage_millis,
            snapshot.stage_counts,
            str(slow).lower(),
            snapshot.slowest_stage,
        )
        extra = {
            "event": "request_timing",
            "environment": self._request_timing.environment,
            "service": self._request_timing.service_name,
            "protocol": "grpc",
            "operation": operation,
            "status": status,
            "trace_id": trace_id,
            "request_id": request_id,
            "total_ms": snapshot.total_ms,
            "stages": snapshot.stage_millis,
            "counts": snapshot.stage_counts,
            "slow": slow,
            "slowest_stage": snapshot.slowest_stage,
        }
        if failed or slow:
            logger.warning(message, *arguments, extra=extra)
        else:
            logger.info(message, *arguments, extra=extra)

    @staticmethod
    def _status_name(
        grpc_context: grpc.aio.ServicerContext,
        failure: BaseException | None,
    ) -> str:
        """Return the gRPC status name; ``context.abort()`` reports the aborted status code."""
        code_method = getattr(grpc_context, "code", None)
        try:
            code = code_method() if callable(code_method) else None
        except Exception:  # status lookup must never break request logging
            code = None
        code_name = getattr(code, "name", None) if code is not None else None
        if failure is None:
            return code_name or "OK"
        abort_error = getattr(grpc.aio, "AbortError", None)
        if isinstance(abort_error, type) and isinstance(failure, abort_error):
            return code_name or "ABORTED"
        return type(failure).__name__
