package com.chaos.authorization.email;

/**
 * 邮箱验证码投递 SPI。
 *
 * <p>容器中有 Spring {@code MailSender}（配置了 {@code spring.mail.*}）时框架自动提供基于 SMTP 的
 * {@link MailEmailSender}；需要 HTML 模板、按客户端或租户区分品牌、或使用第三方邮件服务时注册自己的实现即可替换。</p>
 *
 * <p>在发码请求中同步调用；抛出异常时请求失败，重发冷却会被释放。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
@FunctionalInterface
public interface EmailSender {

    /**
     * 发送一次性登录验证码。
     *
     * @param message 投递内容，含租户、发码客户端与客户端覆盖的模板
     */
    void send(EmailCodeMessage message);
}
