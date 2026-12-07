"""ASGI/WSGI trace propagation middleware and outbound HTTP client helpers."""

from __future__ import annotations

import logging
from collections.abc import Awaitable, Callable, Iterable, Iterator, MutableMapping
from contextvars import Token
from typing import Any, Protocol

from chaos_tracing.context import (
    REQUEST_ID_HEADER,
    SPAN_ID_HEADER,
    TRACE_ID_HEADER,
    TraceContext,
    bind_trace_context,
    build_outgoing_metadata,
    reset_trace_context,
    resolve_inbound_trace_context,
)
from chaos_tracing.timing import (
    RequestTiming,
    RequestTimingOptions,
    _RequestTimingToken,
    bind_request_timing,
    reset_request_timing,
)

logger = logging.getLogger(__name__)

_SLOW_REQUEST_THRESHOLD_MS = 1000.0

Scope = MutableMapping[str, Any]
Receive = Callable[[], Awaitable[MutableMapping[str, Any]]]
Send = Callable[[MutableMapping[str, Any]], Awaitable[None]]
BindContextHook = Callable[[TraceContext], object]
ResetContextHook = Callable[[object], None]


class SupportsHeaders(Protocol):
    """Minimal request protocol satisfied by ``httpx.Request`` and ``requests.PreparedRequest``."""

    @property
    def headers(self) -> MutableMapping[str, str]: ...


def build_outgoing_headers(
    context: TraceContext | None = None,
    *,
    strict: bool = False,
) -> dict[str, str]:
    """Return outbound HTTP headers carrying the current trace and governance context.

    When no inbound context is bound, a fresh trace id and span id are generated automatically
    unless ``strict=True``.
    """
    return dict(build_outgoing_metadata(context, strict=strict))


def inject_outgoing_headers(
    headers: MutableMapping[str, str] | None = None,
    context: TraceContext | None = None,
    *,
    strict: bool = False,
    overwrite: bool = True,
) -> MutableMapping[str, str]:
    """Inject outbound trace and governance headers into a mutable header mapping in place."""
    target: MutableMapping[str, str] = {} if headers is None else headers
    existing_lower = {key.lower() for key in target}
    for name, value in build_outgoing_metadata(context, strict=strict):
        if overwrite or name.lower() not in existing_lower:
            target[name] = value
    return target


def httpx_request_hook(request: SupportsHeaders) -> None:
    """Synchronous HTTP client event hook injecting Chaos trace headers onto outgoing requests."""
    inject_outgoing_headers(request.headers)


async def async_httpx_request_hook(request: SupportsHeaders) -> None:
    """Asynchronous HTTP client event hook for ``httpx.AsyncClient(event_hooks={'request': [...]})``."""
    inject_outgoing_headers(request.headers)


def _headers_from_asgi(scope: Scope) -> dict[str, str]:
    raw: Iterable[tuple[bytes, bytes]] = scope.get("headers") or ()
    return {
        name.decode("latin-1").lower(): value.decode("latin-1")
        for name, value in raw
    }


def _headers_from_wsgi(environ: MutableMapping[str, Any]) -> dict[str, str]:
    headers: dict[str, str] = {}
    for key, value in environ.items():
        if key.startswith("HTTP_") and isinstance(value, str):
            headers[key[5:].replace("_", "-").lower()] = value
    return headers


def _response_headers(context: TraceContext) -> list[tuple[str, str]]:
    """Echo external correlation identifiers without leaking internal SpanId."""
    headers = [(TRACE_ID_HEADER, context.trace_id)]
    if context.request_id:
        headers.append((REQUEST_ID_HEADER, context.request_id))
    return headers


def _log_http_request_timing(
    options: RequestTimingOptions,
    context: TraceContext,
    operation: str,
    status_code: int,
    timing: RequestTiming,
    failure: BaseException | None,
) -> None:
    snapshot = timing.snapshot()
    status = type(failure).__name__ if failure is not None else str(status_code)
    failed = failure is not None or status_code >= 500
    slow = snapshot.total_ms >= _SLOW_REQUEST_THRESHOLD_MS
    message = (
        "event=request_timing env=%s service=%s protocol=http operation=%s "
        "status=%s trace_id=%s request_id=%s total_ms=%s stages=%s counts=%s "
        "slow=%s slowest_stage=%s"
    )
    arguments = (
        options.environment,
        options.service_name,
        operation,
        status,
        context.trace_id,
        context.request_id,
        snapshot.total_ms,
        snapshot.stage_millis,
        snapshot.stage_counts,
        str(slow).lower(),
        snapshot.slowest_stage,
    )
    extra = {
        "event": "request_timing",
        "environment": options.environment,
        "service": options.service_name,
        "protocol": "http",
        "operation": operation,
        "status": status,
        "trace_id": context.trace_id,
        "request_id": context.request_id,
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


class TraceContextASGIMiddleware:
    """ASGI middleware binding an inbound trace context and request timing for HTTP requests."""

    def __init__(
        self,
        app: Callable[[Scope, Receive, Send], Awaitable[None]],
        *,
        request_timing: RequestTimingOptions | None = None,
        bind_context: BindContextHook | None = None,
        reset_context: ResetContextHook | None = None,
    ) -> None:
        if (bind_context is None) != (reset_context is None):
            raise ValueError("bind_context and reset_context must be configured together")
        self.app = app
        self._request_timing = request_timing or RequestTimingOptions()
        self._bind_context = bind_context
        self._reset_context = reset_context

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope.get("type") != "http":
            await self.app(scope, receive, send)
            return

        context = resolve_inbound_trace_context(_headers_from_asgi(scope))
        trace_token = bind_trace_context(context)
        hook_token: object | None = None
        timing: RequestTiming | None = None
        timing_token: _RequestTimingToken | None = None
        status_code = 200
        failure: BaseException | None = None
        method = str(scope.get("method") or "GET")
        path = str(scope.get("path") or "/")
        operation = f"{method} {path}"

        async def send_with_trace(message: MutableMapping[str, Any]) -> None:
            nonlocal status_code
            if message.get("type") == "http.response.start":
                raw_status = message.get("status")
                if isinstance(raw_status, int):
                    status_code = raw_status
                headers = [
                    (key, value)
                    for key, value in (message.get("headers") or ())
                    if key.decode("latin-1").lower() != SPAN_ID_HEADER
                ]
                existing_keys = {key.decode("latin-1").lower() for key, _ in headers}
                for name, value in _response_headers(context):
                    if name.lower() not in existing_keys:
                        headers.append((name.encode("latin-1"), value.encode("latin-1")))
                message = {**message, "headers": headers}
            await send(message)

        try:
            if self._bind_context is not None:
                hook_token = self._bind_context(context)
            if self._request_timing.enabled:
                timing = RequestTiming()
                timing_token = bind_request_timing(timing)
            await self.app(scope, receive, send_with_trace)
        except BaseException as exc:
            failure = exc
            raise
        finally:
            try:
                if timing is not None and timing_token is not None:
                    try:
                        _log_http_request_timing(
                            self._request_timing,
                            context,
                            operation,
                            status_code,
                            timing,
                            failure,
                        )
                    finally:
                        reset_request_timing(timing_token)
            finally:
                try:
                    if self._reset_context is not None and hook_token is not None:
                        self._reset_context(hook_token)
                finally:
                    reset_trace_context(trace_token)


class _StreamingWSGIResponse(Iterator[bytes]):
    """Lazy PEP 3333 WSGI response wrapper preserving streaming/SSE and resetting context on close."""

    def __init__(
        self,
        iterable: Iterable[bytes],
        *,
        context: TraceContext,
        trace_token: Token[TraceContext | None],
        hook_token: object | None,
        reset_context: ResetContextHook | None,
        timing_options: RequestTimingOptions,
        timing: RequestTiming | None,
        timing_token: _RequestTimingToken | None,
        operation: str,
        status_getter: Callable[[], int],
    ) -> None:
        self._iterable = iterable
        self._iterator = iter(iterable)
        self._context = context
        self._trace_token = trace_token
        self._hook_token = hook_token
        self._reset_context = reset_context
        self._timing_options = timing_options
        self._timing = timing
        self._timing_token = timing_token
        self._operation = operation
        self._status_getter = status_getter
        self._closed = False

    def __iter__(self) -> Iterator[bytes]:
        return self

    def __next__(self) -> bytes:
        if self._closed:
            raise StopIteration
        try:
            return next(self._iterator)
        except StopIteration:
            self._finalize(None)
            raise
        except BaseException as exc:
            self._finalize(exc)
            raise

    def close(self) -> None:
        self._finalize(None)

    def _finalize(self, failure: BaseException | None) -> None:
        if self._closed:
            return
        self._closed = True
        try:
            close_fn = getattr(self._iterable, "close", None)
            if callable(close_fn):
                close_fn()
        finally:
            try:
                if self._timing is not None and self._timing_token is not None:
                    try:
                        _log_http_request_timing(
                            self._timing_options,
                            self._context,
                            self._operation,
                            self._status_getter(),
                            self._timing,
                            failure,
                        )
                    finally:
                        reset_request_timing(self._timing_token)
            finally:
                try:
                    if self._reset_context is not None and self._hook_token is not None:
                        self._reset_context(self._hook_token)
                finally:
                    reset_trace_context(self._trace_token)


class TraceContextWSGIMiddleware:
    """WSGI middleware binding an inbound trace context across synchronous and streaming responses."""

    def __init__(
        self,
        app: Callable[..., Iterable[bytes]],
        *,
        request_timing: RequestTimingOptions | None = None,
        bind_context: BindContextHook | None = None,
        reset_context: ResetContextHook | None = None,
    ) -> None:
        if (bind_context is None) != (reset_context is None):
            raise ValueError("bind_context and reset_context must be configured together")
        self.app = app
        self._request_timing = request_timing or RequestTimingOptions()
        self._bind_context = bind_context
        self._reset_context = reset_context

    def __call__(
        self,
        environ: MutableMapping[str, Any],
        start_response: Callable[..., Any],
    ) -> Iterable[bytes]:
        context = resolve_inbound_trace_context(_headers_from_wsgi(environ))
        trace_token = bind_trace_context(context)
        hook_token: object | None = None
        timing: RequestTiming | None = None
        timing_token: _RequestTimingToken | None = None
        status_code = 200
        method = str(environ.get("REQUEST_METHOD") or "GET")
        path = str(environ.get("PATH_INFO") or "/")
        operation = f"{method} {path}"

        def start_response_with_trace(
            status: str,
            headers: list[tuple[str, str]],
            exc_info: Any = None,
        ) -> Any:
            nonlocal status_code
            status_prefix = status.split(" ", 1)[0]
            if status_prefix.isdigit():
                status_code = int(status_prefix)
            filtered = [
                (name, value)
                for name, value in headers
                if name.lower() != SPAN_ID_HEADER
            ]
            existing_keys = {name.lower() for name, _ in filtered}
            for name, value in _response_headers(context):
                if name.lower() not in existing_keys:
                    filtered.append((name, value))
            if exc_info is not None:
                return start_response(status, filtered, exc_info)
            return start_response(status, filtered)

        try:
            if self._bind_context is not None:
                hook_token = self._bind_context(context)
            if self._request_timing.enabled:
                timing = RequestTiming()
                timing_token = bind_request_timing(timing)
            app_iter = self.app(environ, start_response_with_trace)
            return _StreamingWSGIResponse(
                app_iter,
                context=context,
                trace_token=trace_token,
                hook_token=hook_token,
                reset_context=self._reset_context,
                timing_options=self._request_timing,
                timing=timing,
                timing_token=timing_token,
                operation=operation,
                status_getter=lambda: status_code,
            )
        except BaseException as exc:
            try:
                if timing is not None and timing_token is not None:
                    try:
                        _log_http_request_timing(
                            self._request_timing,
                            context,
                            operation,
                            status_code,
                            timing,
                            exc,
                        )
                    finally:
                        reset_request_timing(timing_token)
            finally:
                try:
                    if self._reset_context is not None and hook_token is not None:
                        self._reset_context(hook_token)
                finally:
                    reset_trace_context(trace_token)
            raise
