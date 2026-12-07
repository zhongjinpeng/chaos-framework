package com.chaos.authorization.sms;

import java.time.Duration;

/**
 * 短信验证码下发通道 SPI（由业务应用对接具体云厂商短信网关）。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface SmsSender {

    /**
     * 向目标手机号发送一次性登录验证码。
     *
     * @param tenant 租户标识，单租户场景可为空字符串
     * @param mobile 目标手机号
     * @param code 明文数字验证码
     * @param ttl 验证码有效期
     */
    void send(String tenant, String mobile, String code, Duration ttl);
}
