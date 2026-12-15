package com.chaos.authorization.sms;

/**
 * 拒绝所有验证码的实现。
 *
 * <p>4.3.0 起自动装配默认注册 {@code DefaultSmsCodeService}，不再使用本类；需要彻底禁用短信验证码核验时，
 * 可以把它注册为 {@link SmsCodeVerifier} Bean。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RejectingSmsCodeVerifier implements SmsCodeVerifier {

    /**
     * 默认始终返回校验失败。
     */
    @Override
    public boolean verify(String mobile, String code) {
        return false;
    }
}
