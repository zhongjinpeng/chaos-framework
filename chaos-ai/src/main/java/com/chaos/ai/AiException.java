package com.chaos.ai;

import com.chaos.core.exception.ChaosException;

/**
 * 模型调用异常。
 *
 * <p>{@link #getMessage()} 固定为错误码的默认消息，可以安全返回给终端用户；
 * 厂商返回的原始错误放在 {@link #providerDetail()}，只用于日志排查。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public class AiException extends ChaosException {

    private static final int MAX_DETAIL_LENGTH = 500;

    private final AiErrorCode aiErrorCode;
    private final boolean retryable;
    private final String provider;
    private final int httpStatus;
    private final String providerDetail;

    /**
     * @param errorCode      错误码
     * @param provider       厂商连接名称
     * @param httpStatus     厂商返回的 HTTP 状态，未收到响应时为 0
     * @param providerDetail 厂商返回的原始错误（会截断到 500 字符）
     * @param cause          根因，可以为 {@code null}
     */
    public AiException(AiErrorCode errorCode, String provider, int httpStatus, String providerDetail,
                       Throwable cause) {
        super(errorCode, errorCode.message(), cause);
        this.aiErrorCode = errorCode;
        this.provider = provider;
        this.httpStatus = httpStatus;
        this.providerDetail = truncate(providerDetail);
        this.retryable = switch (errorCode) {
            case AI_RATE_LIMITED, AI_TIMEOUT, AI_UNAVAILABLE -> true;
            default -> false;
        };
    }

    /**
     * 不带根因与 HTTP 状态的便捷构造。
     */
    public AiException(AiErrorCode errorCode, String provider, String providerDetail) {
        this(errorCode, provider, 0, providerDetail, null);
    }

    /**
     * 错误码。
     */
    public AiErrorCode aiErrorCode() {
        return aiErrorCode;
    }

    /**
     * 是否值得重试或切换到备用模型：限流、超时、服务不可用为 {@code true}。
     */
    public boolean retryable() {
        return retryable;
    }

    /**
     * 厂商连接名称。
     */
    public String provider() {
        return provider;
    }

    /**
     * 厂商返回的 HTTP 状态，未收到响应时为 0。
     */
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * 厂商返回的原始错误，可能包含请求内容片段，不要返回给终端用户。
     */
    public String providerDetail() {
        return providerDetail;
    }

    @Override
    public String toString() {
        return getClass().getName() + ": " + aiErrorCode.code() + " provider=" + provider
                + " status=" + httpStatus + " detail=" + providerDetail;
    }

    private static String truncate(String detail) {
        if (detail == null) {
            return "";
        }
        return detail.length() <= MAX_DETAIL_LENGTH ? detail : detail.substring(0, MAX_DETAIL_LENGTH) + "...";
    }
}
