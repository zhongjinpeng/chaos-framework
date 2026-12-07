"""Standard library logging integration aligned with Java logback-json.xml."""

from __future__ import annotations

import logging

from chaos_tracing.context import current_trace_context


class TraceContextLoggingFilter(logging.Filter):
    """Inject Chaos MDC-equivalent fields onto every ``logging.LogRecord``.

    Populates ``traceId``, ``spanId``, ``tenantId``, ``userId``, and ``grayTag`` so Python
    structured logs use the exact same field names as Java ``logback-json.xml``.
    """

    def filter(self, record: logging.LogRecord) -> bool:
        context = current_trace_context()
        fields = vars(record)
        if context is None:
            fields["traceId"] = ""
            fields["spanId"] = ""
            fields["tenantId"] = ""
            fields["userId"] = ""
            fields["grayTag"] = ""
        else:
            fields["traceId"] = context.trace_id
            fields["spanId"] = context.span_id
            fields["tenantId"] = context.tenant_id
            fields["userId"] = context.user_id
            fields["grayTag"] = context.gray_tag
        return True


ChaosTraceLoggingFilter = TraceContextLoggingFilter
