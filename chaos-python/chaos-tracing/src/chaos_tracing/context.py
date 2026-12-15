"""Trace context parsing, storage, W3C baggage, and propagation helpers."""

from __future__ import annotations

import re
import secrets
from collections.abc import Iterable, Mapping
from contextvars import ContextVar, Token
from dataclasses import dataclass, replace

TRACE_ID_HEADER = "x-trace-id"
SPAN_ID_HEADER = "x-span-id"
REQUEST_ID_HEADER = "x-request-id"
TENANT_ID_HEADER = "x-tenant-id"
USER_ID_HEADER = "x-user-id"
GRAY_TAG_HEADER = "x-gray-tag"
TRACEPARENT_HEADER = "traceparent"
TRACESTATE_HEADER = "tracestate"
BAGGAGE_HEADER = "baggage"

_TRACE_ID_KEYS = (TRACE_ID_HEADER, REQUEST_ID_HEADER, "x-correlation-id")
_TRACEPARENT_PATTERN = re.compile(
    r"^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$"
)
_SPAN_ID_PATTERN = re.compile(r"^[0-9a-f]{16}$")
_TRACE_ID_PATTERN = re.compile(r"^[0-9a-f]{32}$")
# Legacy trace ids and request ids come from untrusted clients and are echoed into
# response metadata and logs, so only a conservative character set is accepted.
_LEGACY_ID_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
# Context identifiers (tenantId, userId, grayTag) match Java ContextIdentifiers rules.
_IDENTIFIER_PATTERN = re.compile(r"^[A-Za-z0-9_.:@-]{1,128}$")
# W3C baggage key rules aligned with Java com.chaos.trace.TraceBaggage.
_BAGGAGE_KEY_PATTERN = re.compile(r"^[A-Za-z0-9!#$%&'*+.^_`|~-]{1,128}$")
_MAX_BAGGAGE_VALUE_LENGTH = 256
# W3C baggage limits: at most 64 list-members and 8192 bytes for the whole header.
_MAX_BAGGAGE_MEMBERS = 64
_MAX_BAGGAGE_LENGTH = 8192
_MAX_PROPAGATION_VALUE_LENGTH = 8192
# Same limit as Java W3cTraceContext; the version 00 header is 55 characters long.
_MAX_TRACEPARENT_LENGTH = 512
_VERSION_PATTERN = re.compile(r"^[0-9a-f]{2}$")
# Headers whose repeated occurrences are combined into one comma-separated list (RFC 9110 / W3C).
_LIST_HEADERS = frozenset({TRACESTATE_HEADER, BAGGAGE_HEADER})
_CURRENT_TRACE_CONTEXT: ContextVar[TraceContext | None] = ContextVar(
    "chaos_trace_context",
    default=None,
)

Metadata = Mapping[str, object] | Iterable[tuple[str, object]]


@dataclass(frozen=True, slots=True)
class TraceContext:
    """Immutable trace context for one local service span."""

    trace_id: str
    span_id: str
    parent_span_id: str = ""
    trace_flags: str = "01"
    trace_state: str = ""
    baggage: str = ""
    request_id: str = ""
    tenant_id: str = ""
    user_id: str = ""
    gray_tag: str = ""

    @property
    def traceparent(self) -> str:
        """Return W3C traceparent when the trace and span identifiers are valid."""
        if not _TRACE_ID_PATTERN.fullmatch(self.trace_id):
            return ""
        return f"00-{self.trace_id}-{self.span_id}-{self.trace_flags}"

    @property
    def baggage_entries(self) -> dict[str, str]:
        """Parse W3C baggage header into a sanitized dictionary of key-value pairs."""
        return parse_baggage(self.baggage)

    def with_baggage(self, key: str, value: str) -> TraceContext:
        """Return a new TraceContext with one W3C baggage entry added or updated."""
        return with_baggage_entry(key, value, self)


def parse_baggage(header: str | None) -> dict[str, str]:
    """Parse a W3C baggage header into sanitized key-value entries matching Java TraceBaggage."""
    if header is None or not header.strip():
        return {}
    entries: dict[str, str] = {}
    for raw_entry in header.split(","):
        parts = raw_entry.strip().split("=", 1)
        if len(parts) != 2:
            continue
        key = parts[0].strip()
        value = parts[1].split(";", 1)[0].strip()
        if _is_valid_baggage_key(key) and _is_valid_baggage_value(value):
            entries[key] = value
    return _limit_baggage_entries(entries)


def format_baggage(entries: Mapping[str, str] | None) -> str:
    """Format a mapping of baggage entries into a compliant W3C baggage header string."""
    if not entries:
        return ""
    sanitized: dict[str, str] = {}
    for raw_key, raw_value in entries.items():
        key = raw_key.strip()
        value = raw_value.strip()
        if _is_valid_baggage_key(key) and _is_valid_baggage_value(value):
            sanitized[key] = value
    if not sanitized:
        return ""
    return ",".join(f"{key}={value}" for key, value in _limit_baggage_entries(sanitized).items())


def with_baggage_entry(
    key: str,
    value: str,
    context: TraceContext | None = None,
) -> TraceContext:
    """Return a TraceContext with a validated W3C baggage key-value pair added or replaced."""
    normalized_key = key.strip()
    normalized_value = value.strip()
    if not _is_valid_baggage_key(normalized_key) or not _is_valid_baggage_value(normalized_value):
        raise ValueError("Invalid W3C baggage key or value")
    base_context = context or current_trace_context() or resolve_inbound_trace_context(None)
    merged = parse_baggage(base_context.baggage)
    merged[normalized_key] = normalized_value
    if _limit_baggage_entries(merged) != merged:
        raise ValueError(
            "W3C baggage would exceed 64 entries or 8192 bytes; remove entries before adding more"
        )
    return replace(base_context, baggage=format_baggage(merged))


def resolve_inbound_trace_context(
    metadata: Metadata | None,
    *,
    trust_identity_headers: bool = False,
    trust_gray_header: bool = False,
) -> TraceContext:
    """Resolve inbound propagation values and always create a local SpanId.

    ``x-tenant-id`` / ``x-user-id`` are caller-controlled and are only accepted when
    ``trust_identity_headers=True``; ``x-gray-tag`` only when ``trust_gray_header=True``.
    Enable them only when every caller is a trusted proxy (the Chaos gateway or another
    service that authenticated the user), matching Java ``chaos.web.forwarding.*`` defaults.
    """
    values = _normalize_metadata(metadata)
    parsed_traceparent = _parse_traceparent(values.get(TRACEPARENT_HEADER, ""))

    if parsed_traceparent is not None:
        trace_id, parent_span_id, trace_flags = parsed_traceparent
    else:
        trace_id = _first_valid_legacy_id(values, _TRACE_ID_KEYS) or _new_trace_id()
        parent_span_id = _normalize_span_id(values.get(SPAN_ID_HEADER, ""))
        trace_flags = "01"

    request_id = _sanitize_legacy_id(values.get(REQUEST_ID_HEADER, "")) or trace_id
    return TraceContext(
        trace_id=trace_id,
        span_id=_new_span_id(),
        parent_span_id=parent_span_id,
        trace_flags=trace_flags,
        trace_state=_sanitize_propagation_value(values.get(TRACESTATE_HEADER, "")),
        baggage=_sanitize_propagation_value(values.get(BAGGAGE_HEADER, "")),
        request_id=request_id,
        tenant_id=_trusted_identifier(values, TENANT_ID_HEADER, trust_identity_headers),
        user_id=_trusted_identifier(values, USER_ID_HEADER, trust_identity_headers),
        gray_tag=_trusted_identifier(values, GRAY_TAG_HEADER, trust_gray_header),
    )


def current_trace_context() -> TraceContext | None:
    """Return the trace context bound to the current asynchronous execution context."""
    return _CURRENT_TRACE_CONTEXT.get()


def bind_trace_context(context: TraceContext) -> Token[TraceContext | None]:
    """Bind a trace context and return the token required to restore it."""
    return _CURRENT_TRACE_CONTEXT.set(context)


def reset_trace_context(token: Token[TraceContext | None]) -> None:
    """Restore the trace context that existed before a bind operation."""
    _CURRENT_TRACE_CONTEXT.reset(token)


def build_outgoing_metadata(
    context: TraceContext | None = None,
    *,
    strict: bool = False,
) -> tuple[tuple[str, str], ...]:
    """Build metadata for a downstream call using a new client propagation SpanId.

    When no inbound context is bound (for example in background jobs or CLI tasks),
    a fresh W3C trace id and span id are generated automatically unless ``strict=True``.
    """
    active_context = context or current_trace_context()
    if active_context is None:
        if strict:
            raise RuntimeError("No trace context is bound")
        generated_trace_id = _new_trace_id()
        generated_span_id = _new_span_id()
        return (
            (TRACE_ID_HEADER, generated_trace_id),
            (SPAN_ID_HEADER, generated_span_id),
            (REQUEST_ID_HEADER, generated_trace_id),
            (TRACEPARENT_HEADER, f"00-{generated_trace_id}-{generated_span_id}-01"),
        )

    outgoing_span_id = _new_span_id()
    metadata: list[tuple[str, str]] = [
        (TRACE_ID_HEADER, active_context.trace_id),
        (SPAN_ID_HEADER, outgoing_span_id),
        (REQUEST_ID_HEADER, active_context.request_id or active_context.trace_id),
    ]
    if _TRACE_ID_PATTERN.fullmatch(active_context.trace_id):
        metadata.append(
            (
                TRACEPARENT_HEADER,
                f"00-{active_context.trace_id}-{outgoing_span_id}-{active_context.trace_flags}",
            )
        )
    if active_context.trace_state:
        metadata.append((TRACESTATE_HEADER, active_context.trace_state))
    if active_context.baggage:
        metadata.append((BAGGAGE_HEADER, active_context.baggage))
    if active_context.tenant_id:
        metadata.append((TENANT_ID_HEADER, active_context.tenant_id))
    if active_context.user_id:
        metadata.append((USER_ID_HEADER, active_context.user_id))
    if active_context.gray_tag:
        metadata.append((GRAY_TAG_HEADER, active_context.gray_tag))
    return tuple(metadata)


def _normalize_metadata(metadata: Metadata | None) -> dict[str, str]:
    """Lower-case keys; combine repeated list headers; drop a repeated ``traceparent``.

    Single-value headers keep their first occurrence. ``tracestate`` and ``baggage`` are
    combined with commas as HTTP allows. W3C treats several different ``traceparent``
    values as invalid, so the header is then ignored and a new trace is started.
    """
    if metadata is None:
        return {}
    items = metadata.items() if isinstance(metadata, Mapping) else metadata
    collected: dict[str, list[str]] = {}
    for raw_key, raw_value in items:
        key = str(raw_key).strip().lower()
        if not key:
            continue
        if isinstance(raw_value, bytes):
            value = raw_value.decode("utf-8", errors="replace").strip()
        else:
            value = str(raw_value).strip()
        collected.setdefault(key, []).append(value)
    normalized: dict[str, str] = {}
    for key, values in collected.items():
        if key in _LIST_HEADERS:
            normalized[key] = ",".join(value for value in values if value)
        elif key == TRACEPARENT_HEADER and len(set(values)) > 1:
            normalized[key] = ""
        else:
            normalized[key] = values[0]
    return normalized


def _parse_traceparent(value: str) -> tuple[str, str, str] | None:
    normalized = value.strip().lower()
    if not normalized or len(normalized) > _MAX_TRACEPARENT_LENGTH:
        return None
    parts = normalized.split("-")
    if len(parts) < 4 or not _VERSION_PATTERN.fullmatch(parts[0]) or parts[0] == "ff":
        return None
    # Version 00 has exactly four fields. W3C forward compatibility: a higher version is
    # parsed as version 00 using the first four fields and later fields are ignored.
    if parts[0] == "00" and len(parts) != 4:
        return None
    match = _TRACEPARENT_PATTERN.fullmatch("00-" + "-".join(parts[1:4]))
    if match is None:
        return None
    trace_id, parent_span_id, trace_flags = match.groups()
    if trace_id == "0" * 32 or parent_span_id == "0" * 16:
        return None
    return trace_id, parent_span_id, trace_flags


def _normalize_span_id(value: str) -> str:
    normalized = value.strip().lower()
    if normalized == "0" * 16 or not _SPAN_ID_PATTERN.fullmatch(normalized):
        return ""
    return normalized


def _first_valid_legacy_id(values: Mapping[str, str], keys: tuple[str, ...]) -> str:
    candidates = (_sanitize_legacy_id(values.get(key, "")) for key in keys)
    return next((candidate for candidate in candidates if candidate), "")


def _sanitize_legacy_id(value: str) -> str:
    """Accept only safe legacy identifiers; invalid values are treated as missing."""
    candidate = value.strip()
    return candidate if _LEGACY_ID_PATTERN.fullmatch(candidate) else ""


def _trusted_identifier(values: Mapping[str, str], header: str, trusted: bool) -> str:
    return _sanitize_identifier(values.get(header, "")) if trusted else ""


def _sanitize_identifier(value: str) -> str:
    """Accept only safe tenant, user, or gray-tag identifiers matching Java rules."""
    candidate = value.strip()
    return candidate if _IDENTIFIER_PATTERN.fullmatch(candidate) else ""


def _sanitize_propagation_value(value: str) -> str:
    """Drop control characters; drop non-ASCII or oversized propagation headers entirely.

    HTTP and gRPC metadata only carry printable ASCII safely: a non-ASCII byte forwarded
    as-is makes the outbound gRPC call fail, so such headers are treated as missing.
    """
    cleaned = "".join(character for character in value if character.isprintable()).strip()
    if not cleaned.isascii() or len(cleaned) > _MAX_PROPAGATION_VALUE_LENGTH:
        return ""
    return cleaned


def _is_valid_baggage_key(key: str) -> bool:
    return bool(_BAGGAGE_KEY_PATTERN.fullmatch(key))


def _is_valid_baggage_value(value: str) -> bool:
    """Printable ASCII without the list (``,``) and property (``;``) separators.

    Non-ASCII text must be percent-encoded by the caller (``urllib.parse.quote``).
    """
    return len(value) <= _MAX_BAGGAGE_VALUE_LENGTH and all(
        32 <= ord(ch) <= 126 and ch not in {",", ";"} for ch in value
    )


def _limit_baggage_entries(entries: dict[str, str]) -> dict[str, str]:
    """Keep the leading entries that fit within W3C limits (64 members, 8192 bytes)."""
    limited: dict[str, str] = {}
    length = 0
    for key, value in entries.items():
        member_length = len(key) + 1 + len(value) + (1 if limited else 0)
        if len(limited) >= _MAX_BAGGAGE_MEMBERS or length + member_length > _MAX_BAGGAGE_LENGTH:
            break
        limited[key] = value
        length += member_length
    return limited


def _new_trace_id() -> str:
    return _random_non_zero_hex(16)


def _new_span_id() -> str:
    return _random_non_zero_hex(8)


def _random_non_zero_hex(byte_count: int) -> str:
    while True:
        value = secrets.token_hex(byte_count)
        if any(character != "0" for character in value):
            return value
