package com.chaos.authorization.sms;

import java.time.Duration;
import java.util.Objects;

/**
 * 一次短信验证码投递的内容。
 *
 * @param tenant 租户标识，单租户场景为空字符串
 * @param clientId 发码的 OAuth2 客户端 ID；匿名发码时为 {@code null}
 * @param mobile 目标手机号（调用方传入值去除首尾空格）
 * @param code 明文数字验证码
 * @param ttl 验证码有效期
 * @author Michael
 * @since 4.3.0
 */
public record SmsCodeMessage(String tenant, String clientId, String mobile, String code, Duration ttl) {

    /**
     * 校验必填项。
     */
    public SmsCodeMessage {
        tenant = tenant == null ? "" : tenant;
        Objects.requireNonNull(mobile, "mobile must not be null");
        Objects.requireNonNull(code, "code must not be null");
        Objects.requireNonNull(ttl, "ttl must not be null");
    }
}
