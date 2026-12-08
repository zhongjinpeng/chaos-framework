"""Public API for Chaos Python tracing."""

from __future__ import annotations

from typing import TYPE_CHECKING

from chaos_tracing.context import (
    BAGGAGE_HEADER,
    GRAY_TAG_HEADER,
    REQUEST_ID_HEADER,
    SPAN_ID_HEADER,
    TENANT_ID_HEADER,
    TRACE_ID_HEADER,
    TRACEPARENT_HEADER,
    TRACESTATE_HEADER,
    USER_ID_HEADER,
    TraceContext,
    bind_trace_context,
    build_outgoing_metadata,
    current_trace_context,
    format_baggage,
    parse_baggage,
    reset_trace_context,
    resolve_inbound_trace_context,
    with_baggage_entry,
)
from chaos_tracing.http import (
    TraceContextASGIMiddleware,
    TraceContextWSGIMiddleware,
    async_httpx_request_hook,
    async_httpx_response_hook,
    build_async_httpx_event_hooks,
    build_httpx_event_hooks,
    build_outgoing_headers,
    httpx_request_hook,
    httpx_response_hook,
    inject_outgoing_headers,
    trace_async_client_call,
    trace_outbound_http,
)
from chaos_tracing.log import ChaosTraceLoggingFilter, TraceContextLoggingFilter
from chaos_tracing.timing import (
    RequestTiming,
    RequestTimingOptions,
    RequestTimingSnapshot,
    StageTiming,
    current_request_timing,
    timing_stage,
)

if TYPE_CHECKING:
    from chaos_tracing.grpc import GrpcClientTraceInterceptor, GrpcServerTraceInterceptor

    HAS_GRPC: bool = True
else:
    try:
        from chaos_tracing.grpc import GrpcClientTraceInterceptor, GrpcServerTraceInterceptor

        HAS_GRPC = True
    except ImportError:
        HAS_GRPC = False

        class _MissingGrpcDependency:
            """Placeholder raising an actionable ImportError when optional grpcio is absent."""

            def __init__(self, *args: object, **kwargs: object) -> None:
                raise ImportError(
                    "gRPC interceptors require optional dependency 'grpcio'. "
                    "Install with: pip install 'chaos-tracing[grpc]'"
                )

        GrpcClientTraceInterceptor = _MissingGrpcDependency
        GrpcServerTraceInterceptor = _MissingGrpcDependency

__all__ = [
    "BAGGAGE_HEADER",
    "GRAY_TAG_HEADER",
    "HAS_GRPC",
    "REQUEST_ID_HEADER",
    "SPAN_ID_HEADER",
    "TENANT_ID_HEADER",
    "TRACEPARENT_HEADER",
    "TRACESTATE_HEADER",
    "TRACE_ID_HEADER",
    "USER_ID_HEADER",
    "ChaosTraceLoggingFilter",
    "GrpcClientTraceInterceptor",
    "GrpcServerTraceInterceptor",
    "RequestTiming",
    "RequestTimingOptions",
    "RequestTimingSnapshot",
    "StageTiming",
    "TraceContext",
    "TraceContextASGIMiddleware",
    "TraceContextLoggingFilter",
    "TraceContextWSGIMiddleware",
    "async_httpx_request_hook",
    "async_httpx_response_hook",
    "bind_trace_context",
    "build_async_httpx_event_hooks",
    "build_httpx_event_hooks",
    "build_outgoing_headers",
    "build_outgoing_metadata",
    "current_request_timing",
    "current_trace_context",
    "format_baggage",
    "httpx_request_hook",
    "httpx_response_hook",
    "inject_outgoing_headers",
    "parse_baggage",
    "reset_trace_context",
    "resolve_inbound_trace_context",
    "timing_stage",
    "trace_async_client_call",
    "trace_outbound_http",
    "with_baggage_entry",
]
