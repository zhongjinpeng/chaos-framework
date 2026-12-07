package com.chaos.authorization.sms;

/**
 * 校验 {@code grant_type=sms_code} 使用的一次性短信验证码。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface SmsCodeVerifier {

    /**
     * 校验手机号与验证码。
     *
     * @param mobile 提交到 token 端点的手机号
     * @param code 提交到 token 端点的验证码
     * @return 验证码有效且可被消费时返回 {@code true}
     */
    boolean verify(String mobile, String code);

    /**
     * 按租户标识与手机号校验一次性短信验证码。
     *
     * <p>默认兼容不区分租户的旧实现，直接委托 {@link #verify(String, String)}。</p>
     *
     * @param tenant 提交到 token 端点的租户标识，未传时为空字符串
     * @param mobile 提交到 token 端点的手机号
     * @param code 提交到 token 端点的验证码
     * @return 验证码有效且可被消费时返回 {@code true}
     */
    default boolean verify(String tenant, String mobile, String code) {
        return verify(mobile, code);
    }
}
