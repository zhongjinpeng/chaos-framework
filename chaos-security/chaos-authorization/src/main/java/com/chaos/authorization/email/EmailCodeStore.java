package com.chaos.authorization.email;

import com.chaos.authorization.code.VerificationCodeStore;

/**
 * 邮箱验证码存储端口。方法与 {@link VerificationCodeStore} 相同，{@code target} 为规范化后的邮箱；
 * 单独的类型让短信与邮件两个渠道的存储 Bean 可以按类型区分注入。
 *
 * @author Michael
 * @since 4.3.0
 */
public interface EmailCodeStore extends VerificationCodeStore {
}
