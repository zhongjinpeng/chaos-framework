package com.chaos.core.exception;

import java.util.Map;

/**
 * 错误码到 HTTP 状态码的统一约定，Servlet 与 WebFlux 两套异常处理共用，保证同一错误码在两种技术栈返回相同状态。
 *
 * <p>业务错误码命名为 {@code {服务前缀}_{语义}}（如 {@code ORDER_NOT_FOUND}），HTTP 状态由语义后缀决定：</p>
 * <table>
 *     <caption>语义后缀与 HTTP 状态</caption>
 *     <tr><th>后缀</th><th>状态</th></tr>
 *     <tr><td>{@code _NOT_FOUND}</td><td>404</td></tr>
 *     <tr><td>{@code _UNAUTHORIZED}、{@code _INVALID_TOKEN}</td><td>401</td></tr>
 *     <tr><td>{@code _FORBIDDEN}</td><td>403</td></tr>
 *     <tr><td>{@code _CONFLICT}、{@code _DUPLICATE}（含 {@code _DUPLICATE_}）、{@code _CONCURRENT_MODIFICATION}</td><td>409</td></tr>
 *     <tr><td>{@code _RATE_LIMITED}</td><td>429</td></tr>
 *     <tr><td>{@code _INTERNAL_ERROR}</td><td>500</td></tr>
 *     <tr><td>{@code _UNAVAILABLE}、{@code _TIMEOUT}</td><td>503</td></tr>
 * </table>
 *
 * <p>无匹配后缀时：业务异常（{@link BizException}，表示业务规则拒绝）为 400，其他异常为 500。
 * 设计原因：业务拒绝若返回 5xx，网关熔断会把它计为故障、监控会告警、客户端可能重试，且 5xx 响应会隐藏业务提示。</p>
 *
 * <p>框架内置的 {@link CommonErrorCode} 使用显式映射（如 {@code COMMON_BAD_GATEWAY} 为 502）；
 * 纯数字错误码（历史写法，如 {@code "404"}）在 400–599 范围内按数值返回。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ErrorCodeConventions {

    private static final Map<String, Integer> COMMON_STATUS = Map.ofEntries(
            Map.entry(CommonErrorCode.BAD_REQUEST.code(), 400),
            Map.entry(CommonErrorCode.UNAUTHORIZED.code(), 401),
            Map.entry(CommonErrorCode.FORBIDDEN.code(), 403),
            Map.entry(CommonErrorCode.NOT_FOUND.code(), 404),
            Map.entry(CommonErrorCode.METHOD_NOT_ALLOWED.code(), 405),
            Map.entry(CommonErrorCode.CONFLICT.code(), 409),
            Map.entry(CommonErrorCode.IDEMPOTENT_REJECTED.code(), 409),
            Map.entry(CommonErrorCode.UNSUPPORTED_MEDIA_TYPE.code(), 415),
            Map.entry(CommonErrorCode.IDEMPOTENT_PAYLOAD_MISMATCH.code(), 422),
            Map.entry(CommonErrorCode.TOO_MANY_REQUESTS.code(), 429),
            Map.entry(CommonErrorCode.INTERNAL_ERROR.code(), 500),
            Map.entry(CommonErrorCode.SUCCESS.code(), 500),
            Map.entry(CommonErrorCode.BAD_GATEWAY.code(), 502),
            Map.entry(CommonErrorCode.SERVICE_UNAVAILABLE.code(), 503));

    private ErrorCodeConventions() {
    }

    /**
     * 解析错误码对应的 HTTP 状态码。
     *
     * @param code 错误码，可为 {@code null}
     * @param businessException 是否为业务异常（{@link BizException}）；决定无匹配后缀时返回 400 还是 500
     * @return HTTP 状态码
     */
    public static int httpStatus(String code, boolean businessException) {
        if (code == null || code.isBlank()) {
            return 500;
        }
        Integer common = COMMON_STATUS.get(code);
        if (common != null) {
            return common;
        }
        if (code.chars().allMatch(Character::isDigit)) {
            int numeric = code.length() <= 3 ? Integer.parseInt(code) : 0;
            return numeric >= 400 && numeric <= 599 ? numeric : 500;
        }
        int bySuffix = statusBySuffix(code);
        if (bySuffix != 0) {
            return bySuffix;
        }
        return businessException ? 400 : 500;
    }

    /**
     * 仅按语义后缀推断 HTTP 状态码。
     *
     * @param code 错误码，不能为 {@code null}
     * @return 匹配的状态码；无匹配后缀时返回 {@code 0}
     */
    public static int statusBySuffix(String code) {
        if (code.endsWith("_NOT_FOUND")) {
            return 404;
        }
        if (code.endsWith("_UNAUTHORIZED") || code.endsWith("_INVALID_TOKEN")) {
            return 401;
        }
        if (code.endsWith("_FORBIDDEN")) {
            return 403;
        }
        if (code.endsWith("_CONFLICT") || code.endsWith("_DUPLICATE") || code.contains("_DUPLICATE_")
                || code.endsWith("_CONCURRENT_MODIFICATION")) {
            return 409;
        }
        if (code.endsWith("_RATE_LIMITED")) {
            return 429;
        }
        if (code.endsWith("_INTERNAL_ERROR")) {
            return 500;
        }
        if (code.endsWith("_UNAVAILABLE") || code.endsWith("_TIMEOUT")) {
            return 503;
        }
        return 0;
    }

    /**
     * 为框架层 HTTP 错误（如 404 路由不存在、405 方法不支持、415 媒体类型不支持）选择错误码，Servlet 与 WebFlux 共用。
     *
     * <p>有对应 {@link CommonErrorCode} 的状态使用内置码；其余 4xx 使用 {@code COMMON_<状态名>}（如 410 为
     * {@code COMMON_GONE}），无法识别的状态使用 {@code COMMON_HTTP_ERROR}；其余 5xx 统一为
     * {@link CommonErrorCode#INTERNAL_ERROR}，不暴露具体故障类型。</p>
     *
     * @param status HTTP 状态码
     * @param statusName 状态枚举名，如 {@code GONE}；无法识别时传 {@code null}
     * @param reasonPhrase 状态原因短语，如 {@code Gone}；无法识别时传 {@code null}
     * @return 错误码
     */
    public static ErrorCode forHttpStatus(int status, String statusName, String reasonPhrase) {
        return switch (status) {
            case 400 -> CommonErrorCode.BAD_REQUEST;
            case 401 -> CommonErrorCode.UNAUTHORIZED;
            case 403 -> CommonErrorCode.FORBIDDEN;
            case 404 -> CommonErrorCode.NOT_FOUND;
            case 405 -> CommonErrorCode.METHOD_NOT_ALLOWED;
            case 409 -> CommonErrorCode.CONFLICT;
            case 415 -> CommonErrorCode.UNSUPPORTED_MEDIA_TYPE;
            case 429 -> CommonErrorCode.TOO_MANY_REQUESTS;
            case 503 -> CommonErrorCode.SERVICE_UNAVAILABLE;
            default -> status >= 500 ? CommonErrorCode.INTERNAL_ERROR
                    : new HttpStatusErrorCode(stableStatusName(statusName), reasonPhrase);
        };
    }

    /**
     * 错误码是对外契约，不随 HTTP 状态枚举改名而变化。Spring Framework 7 按 RFC 9110 把 413/422 改名为
     * {@code CONTENT_TOO_LARGE} / {@code UNPROCESSABLE_CONTENT}，这里映射回此前对外公布的名字。
     */
    private static String stableStatusName(String statusName) {
        if ("CONTENT_TOO_LARGE".equals(statusName)) {
            return "PAYLOAD_TOO_LARGE";
        }
        if ("UNPROCESSABLE_CONTENT".equals(statusName)) {
            return "UNPROCESSABLE_ENTITY";
        }
        return statusName;
    }

    /**
     * 未单独定义的 HTTP 状态错误码：{@code COMMON_<状态名>}，状态无法识别时为 {@code COMMON_HTTP_ERROR}。
     */
    private record HttpStatusErrorCode(String statusName, String reasonPhrase) implements ErrorCode {

        @Override
        public String code() {
            return statusName == null || statusName.isBlank() ? "COMMON_HTTP_ERROR" : "COMMON_" + statusName;
        }

        @Override
        public String message() {
            return reasonPhrase == null || reasonPhrase.isBlank() ? "error" : reasonPhrase.toLowerCase(java.util.Locale.ROOT);
        }
    }
}
