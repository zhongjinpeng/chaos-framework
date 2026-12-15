from __future__ import annotations

import logging
from pathlib import Path

import pytest

import chaos_tracing
from chaos_tracing import (
    TraceContextLoggingFilter,
    bind_trace_context,
    build_outgoing_metadata,
    current_trace_context,
    format_baggage,
    parse_baggage,
    reset_trace_context,
    resolve_inbound_trace_context,
    with_baggage_entry,
)

TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736"
UPSTREAM_SPAN_ID = "00f067aa0ba902b7"


def test_package_ships_pep561_py_typed_marker() -> None:
    package_dir = Path(chaos_tracing.__file__).resolve().parent
    assert (package_dir / "py.typed").is_file()


def test_inherits_w3c_trace_and_governance_headers() -> None:
    context = resolve_inbound_trace_context(
        (
            ("x-trace-id", "legacy-trace"),
            ("x-span-id", UPSTREAM_SPAN_ID),
            ("traceparent", f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),
            ("tracestate", "vendor=state"),
            ("baggage", "tenant=acme"),
            ("x-tenant-id", "tenant-acme"),
            ("x-user-id", "user@acme.com"),
            ("x-gray-tag", "canary-v2.1"),
        ),
        trust_identity_headers=True,
        trust_gray_header=True,
    )

    assert context.trace_id == TRACE_ID
    assert context.parent_span_id == UPSTREAM_SPAN_ID
    assert context.span_id != UPSTREAM_SPAN_ID
    assert len(context.span_id) == 16
    assert context.traceparent == f"00-{TRACE_ID}-{context.span_id}-01"
    assert context.trace_state == "vendor=state"
    assert context.baggage == "tenant=acme"
    assert context.baggage_entries == {"tenant": "acme"}
    assert context.tenant_id == "tenant-acme"
    assert context.user_id == "user@acme.com"
    assert context.gray_tag == "canary-v2.1"


def test_creates_full_identifiers_when_metadata_is_missing() -> None:
    context = resolve_inbound_trace_context(None)

    assert len(context.trace_id) == 32
    assert len(context.span_id) == 16
    assert context.parent_span_id == ""
    assert context.request_id == context.trace_id
    assert context.tenant_id == ""
    assert context.user_id == ""
    assert context.gray_tag == ""


def test_bind_and_reset_restore_previous_context() -> None:
    context = resolve_inbound_trace_context(None)

    token = bind_trace_context(context)
    assert current_trace_context() == context
    reset_trace_context(token)

    assert current_trace_context() is None


def test_outgoing_metadata_propagates_governance_headers_and_new_span() -> None:
    context = resolve_inbound_trace_context(
        {
            "traceparent": f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01",
            "x-tenant-id": "tenant-a",
            "x-user-id": "10001",
            "x-gray-tag": "gray-blue",
        },
        trust_identity_headers=True,
        trust_gray_header=True,
    )

    metadata = dict(build_outgoing_metadata(context))

    assert metadata["x-trace-id"] == TRACE_ID
    assert metadata["x-span-id"] != context.span_id
    assert metadata["traceparent"] == f"00-{TRACE_ID}-{metadata['x-span-id']}-01"
    assert metadata["x-tenant-id"] == "tenant-a"
    assert metadata["x-user-id"] == "10001"
    assert metadata["x-gray-tag"] == "gray-blue"


def test_outgoing_metadata_generates_fresh_trace_when_unbound_unless_strict() -> None:
    assert current_trace_context() is None

    generated = dict(build_outgoing_metadata())
    assert len(generated["x-trace-id"]) == 32
    assert len(generated["x-span-id"]) == 16
    assert generated["x-request-id"] == generated["x-trace-id"]
    assert generated["traceparent"] == (
        f"00-{generated['x-trace-id']}-{generated['x-span-id']}-01"
    )
    assert "x-tenant-id" not in generated

    with pytest.raises(RuntimeError, match="No trace context is bound"):
        build_outgoing_metadata(strict=True)


def test_rejects_unsafe_legacy_and_governance_identifiers() -> None:
    context = resolve_inbound_trace_context(
        (
            ("x-trace-id", "evil\r\nx-injected: 1"),
            ("x-request-id", "<script>"),
            ("x-tenant-id", "tenant' OR '1'='1"),
            ("x-user-id", "bad\nuser"),
            ("x-gray-tag", "gray tag with spaces"),
            ("tracestate", "vendor=state\n"),
        ),
        trust_identity_headers=True,
        trust_gray_header=True,
    )

    assert len(context.trace_id) == 32
    assert context.request_id == context.trace_id
    assert context.tenant_id == ""
    assert context.user_id == ""
    assert context.gray_tag == ""
    assert context.trace_state == "vendor=state"


def test_parses_future_traceparent_version_forward_compatibly() -> None:
    context = resolve_inbound_trace_context(
        (("traceparent", f"01-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01-extra"),)
    )

    assert context.trace_id == TRACE_ID
    assert context.parent_span_id == UPSTREAM_SPAN_ID


def test_structured_w3c_baggage_parse_format_and_update() -> None:
    assert parse_baggage(None) == {}
    assert parse_baggage("   ") == {}

    parsed = parse_baggage(
        "channel=miniapp;prop=1, region = cn-east , bad key=val, ok=v2, too_long=" + ("a" * 300)
    )
    assert parsed == {"channel": "miniapp", "region": "cn-east", "ok": "v2"}

    formatted = format_baggage(
        {
            "channel": "web",
            "invalid key": "ignored",
            "bad_val": "has,comma",
            "experiment": "checkout-v2",
        }
    )
    assert formatted == "channel=web,experiment=checkout-v2"
    assert format_baggage({}) == ""

    base = resolve_inbound_trace_context({"baggage": "channel=app"})
    updated = with_baggage_entry("experiment", "v2", base).with_baggage("channel", "h5")
    assert updated.baggage == "channel=h5,experiment=v2"
    assert updated.baggage_entries == {"channel": "h5", "experiment": "v2"}
    assert dict(build_outgoing_metadata(updated))["baggage"] == "channel=h5,experiment=v2"

    with pytest.raises(ValueError, match="Invalid W3C baggage"):
        with_baggage_entry("bad key", "ok", base)
    with pytest.raises(ValueError, match="Invalid W3C baggage"):
        with_baggage_entry("valid_key", "bad;value", base)


def test_logging_filter_injects_logback_compatible_fields() -> None:
    log_filter = TraceContextLoggingFilter()
    formatter = logging.Formatter(
        "%(traceId)s|%(spanId)s|%(tenantId)s|%(userId)s|%(grayTag)s|%(message)s"
    )
    unbound_record = logging.LogRecord(
        name="demo", level=logging.INFO, pathname=__file__, lineno=1, msg="hello", args=(), exc_info=None
    )
    assert log_filter.filter(unbound_record) is True
    assert formatter.format(unbound_record) == "|||||hello"

    context = resolve_inbound_trace_context(
        {
            "traceparent": f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01",
            "x-tenant-id": "tenant-a",
            "x-user-id": "u-42",
            "x-gray-tag": "v2",
        },
        trust_identity_headers=True,
        trust_gray_header=True,
    )
    token = bind_trace_context(context)
    try:
        bound_record = logging.LogRecord(
            name="demo", level=logging.INFO, pathname=__file__, lineno=2, msg="bound", args=(), exc_info=None
        )
        assert log_filter.filter(bound_record) is True
        assert formatter.format(bound_record) == (
            f"{TRACE_ID}|{context.span_id}|tenant-a|u-42|v2|bound"
        )
    finally:
        reset_trace_context(token)


def test_higher_traceparent_version_with_exactly_four_fields_is_accepted() -> None:
    context = resolve_inbound_trace_context(
        (("traceparent", f"01-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),)
    )

    assert context.trace_id == TRACE_ID
    assert context.parent_span_id == UPSTREAM_SPAN_ID


@pytest.mark.parametrize(
    "traceparent",
    [
        f"ff-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01",
        f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01-extra",
        f"00-{'0' * 32}-{UPSTREAM_SPAN_ID}-01",
        f"00-{TRACE_ID}-{'0' * 16}-01",
        f"0x-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01",
        f"01-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01-" + "x" * 600,
    ],
)
def test_invalid_traceparent_starts_a_new_trace(traceparent: str) -> None:
    context = resolve_inbound_trace_context((("traceparent", traceparent),))

    assert context.trace_id != TRACE_ID
    assert context.parent_span_id == ""


def test_conflicting_duplicate_traceparent_is_ignored_and_list_headers_are_combined() -> None:
    other_trace = "a" * 32
    context = resolve_inbound_trace_context(
        (
            ("traceparent", f"00-{TRACE_ID}-{UPSTREAM_SPAN_ID}-01"),
            ("traceparent", f"00-{other_trace}-{UPSTREAM_SPAN_ID}-01"),
            ("baggage", "a=1"),
            ("baggage", "b=2"),
            ("tracestate", "x=1"),
            ("tracestate", "y=2"),
        )
    )

    assert context.trace_id not in (TRACE_ID, other_trace)
    assert context.baggage_entries == {"a": "1", "b": "2"}
    assert context.trace_state == "x=1,y=2"


def test_identity_headers_are_ignored_unless_trusted() -> None:
    headers = {"x-tenant-id": "tenant-a", "x-user-id": "10001", "x-gray-tag": "canary"}

    untrusted = resolve_inbound_trace_context(headers)
    assert (untrusted.tenant_id, untrusted.user_id, untrusted.gray_tag) == ("", "", "")

    identity_only = resolve_inbound_trace_context(headers, trust_identity_headers=True)
    assert (identity_only.tenant_id, identity_only.user_id, identity_only.gray_tag) == (
        "tenant-a",
        "10001",
        "",
    )
    assert "x-tenant-id" not in dict(build_outgoing_metadata(untrusted))


def test_baggage_respects_w3c_member_and_size_limits() -> None:
    many = {f"k{index}": "v" for index in range(70)}
    assert len(parse_baggage(format_baggage(many))) == 64

    large = {f"k{index}": "v" * 256 for index in range(40)}
    formatted = format_baggage(large)
    assert len(formatted) <= 8192
    assert parse_baggage(formatted) == dict(list(large.items())[: len(parse_baggage(formatted))])

    context = resolve_inbound_trace_context(None)
    for index in range(31):
        context = context.with_baggage(f"k{index}", "v" * 256)
    with pytest.raises(ValueError, match="exceed"):
        for index in range(31, 40):
            context = context.with_baggage(f"k{index}", "v" * 256)
    assert len(context.baggage) <= 8192


def test_baggage_and_tracestate_reject_non_ascii_values() -> None:
    with pytest.raises(ValueError, match="Invalid W3C baggage"):
        with_baggage_entry("city", "héllo")
    assert format_baggage({"city": "héllo", "ok": "1"}) == "ok=1"

    context = resolve_inbound_trace_context(
        (("baggage", "city=héllo"), ("tracestate", "vendor=é"))
    )
    assert context.baggage == ""
    assert context.trace_state == ""
    assert "baggage" not in dict(build_outgoing_metadata(context))
