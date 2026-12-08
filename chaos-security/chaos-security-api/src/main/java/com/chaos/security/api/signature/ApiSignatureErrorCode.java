package com.chaos.security.api.signature;

import com.chaos.core.exception.ErrorCode;

/**
 * 开放 API 签名校验错误码，均返回 HTTP 401。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ApiSignatureErrorCode implements ErrorCode {

    /**
     * 缺少签名请求头或格式错误。
     */
    API_SIGNATURE_MISSING_UNAUTHORIZED("missing or malformed signature headers: X-App-Key, X-Timestamp, X-Nonce, X-Signature"),

    /**
     * 时间戳超出允许的时间窗口。
     */
    API_SIGNATURE_EXPIRED_UNAUTHORIZED("request timestamp out of allowed window; check client clock"),

    /**
     * nonce 已被使用。
     */
    API_SIGNATURE_REPLAYED_UNAUTHORIZED("duplicate nonce; request already processed"),

    /**
     * AppKey 不存在、已停用或签名不匹配。
     */
    API_SIGNATURE_INVALID_UNAUTHORIZED("invalid api signature");

    private final String message;

    ApiSignatureErrorCode(String message) {
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String message() {
        return message;
    }
}
