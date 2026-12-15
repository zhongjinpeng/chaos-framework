package com.chaos.authorization.email;

/**
 * 邮箱验证码核验 SPI，供 {@code grant_type=email_code} 使用。
 *
 * @author Michael
 * @since 4.3.0
 */
@FunctionalInterface
public interface EmailCodeVerifier {

    /**
     * 核验并一次性消费邮箱验证码。
     *
     * @param tenant 租户标识，可为空字符串
     * @param email 用户填写的邮箱
     * @param code 用户填写的验证码
     * @return 匹配且未过期时返回 {@code true}
     */
    boolean verify(String tenant, String email, String code);
}
