package com.chaos.http.client.feign;

import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.exception.ErrorCode;
import com.chaos.core.exception.ErrorCodeConventions;
import java.util.Objects;

/**
 * 透传下游微服务错误码的轻量 {@link ErrorCode} 实现。
 *
 * <p>下游的认证/授权失败（按 {@link ErrorCodeConventions} 映射为 401 或 403 的错误码，如
 * {@code COMMON_UNAUTHORIZED}、{@code ORDER_FORBIDDEN}、{@code "401"}）是本服务以服务身份调用下游时的故障，
 * 与终端用户本人的登录态无关；原样透传会让前端把用户登出或提示无权限。这类错误码对外改写为
 * {@link CommonErrorCode#BAD_GATEWAY}（HTTP 502，默认文案与国际化 key 同该内置码），原始错误码与文案保留在
 * {@link #remoteCode()} / {@link #remoteMessage()} 与 {@link #toString()} 中供日志排查。
 * 其他错误码（如 400 参数校验、404、409）照常透传。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class RemoteServiceErrorCode implements ErrorCode {

    private final String code;

    private final String message;

    private final boolean masked;

    public RemoteServiceErrorCode(String code, String message) {
        this.code = (code == null || code.isBlank()) ? "COMMON_INTERNAL_ERROR" : code;
        this.message = (message == null || message.isBlank()) ? "remote service error" : message;
        int status = ErrorCodeConventions.httpStatus(this.code, true);
        this.masked = status == 401 || status == 403;
    }

    /**
     * 对外错误码；下游认证/授权失败时为 {@code COMMON_BAD_GATEWAY}，其余为下游原始错误码。
     */
    @Override
    public String code() {
        return masked ? CommonErrorCode.BAD_GATEWAY.code() : code;
    }

    /**
     * 默认文案；下游认证/授权失败时使用 {@link CommonErrorCode#BAD_GATEWAY} 的文案，不透传下游原文。
     */
    @Override
    public String message() {
        return masked ? CommonErrorCode.BAD_GATEWAY.message() : message;
    }

    @Override
    public String messageKey() {
        return masked ? CommonErrorCode.BAD_GATEWAY.messageKey() : "";
    }

    /**
     * 下游返回的原始错误码，仅用于日志与排查。
     *
     * @return 原始错误码，空白时为 {@code COMMON_INTERNAL_ERROR}
     */
    public String remoteCode() {
        return code;
    }

    /**
     * 下游返回的原始错误文案，仅用于日志与排查。
     *
     * @return 原始文案，空白时为 {@code remote service error}
     */
    public String remoteMessage() {
        return message;
    }

    /**
     * 下游认证/授权失败是否已被改写为 {@link CommonErrorCode#BAD_GATEWAY}。
     *
     * @return 改写时为 {@code true}
     */
    public boolean authFailureMasked() {
        return masked;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof RemoteServiceErrorCode that)) {
            return false;
        }
        return Objects.equals(code, that.code) && Objects.equals(message, that.message);
    }

    @Override
    public int hashCode() {
        return Objects.hash(code, message);
    }

    @Override
    public String toString() {
        return masked
                ? "RemoteServiceErrorCode[" + code() + " <- remote " + code + ": " + message + "]"
                : "RemoteServiceErrorCode[" + code + ": " + message + "]";
    }
}
