package com.chaos.authorization.sms;

import java.time.Duration;

/**
 * 短信验证码下发通道 SPI（由业务应用对接具体云厂商短信网关）。
 *
 * <p>在发码请求中同步调用；抛出异常时请求失败，重发冷却会被释放。</p>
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

    /**
     * 发送一次性登录验证码，带发码客户端等上下文。
     *
     * <p>框架发码时调用本方法；默认委托给 {@link #send(String, String, String, Duration)}。需要按客户端区分短信签名或模板时
     * 覆盖本方法（此时四参数方法可以直接抛出 {@link UnsupportedOperationException}）。</p>
     *
     * @param message 投递内容
     * @since 4.3.0
     */
    default void send(SmsCodeMessage message) {
        send(message.tenant(), message.mobile(), message.code(), message.ttl());
    }
}
