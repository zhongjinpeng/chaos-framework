package com.chaos.authorization.email;

import java.time.Duration;
import java.util.Objects;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

/**
 * 基于 Spring {@link MailSender}（SMTP，由 {@code spring.mail.*} 配置）的纯文本邮箱验证码投递。
 *
 * <p>发件人、主题与正文优先使用发码客户端的覆盖值（{@link EmailCodeMessage}），没有覆盖时使用构造参数。
 * 主题与正文模板支持占位符 {@code {code}}（验证码）、{@code {minutes}}（有效分钟数，向上取整）
 * 与 {@code {tenant}}（租户标识）。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class MailEmailSender implements EmailSender {

    private static final long SECONDS_PER_MINUTE = 60;

    private final MailSender mailSender;

    private final String from;

    private final String subjectTemplate;

    private final String textTemplate;

    /**
     * 创建 SMTP 邮箱验证码投递。
     *
     * @param mailSender Spring 邮件发送器
     * @param from 发件人地址，为空时由 SMTP 服务决定
     * @param subjectTemplate 主题模板
     * @param textTemplate 正文模板
     */
    public MailEmailSender(MailSender mailSender, String from, String subjectTemplate, String textTemplate) {
        this.mailSender = Objects.requireNonNull(mailSender, "mailSender must not be null");
        this.from = from;
        this.subjectTemplate = Objects.requireNonNull(subjectTemplate, "subjectTemplate must not be null");
        this.textTemplate = Objects.requireNonNull(textTemplate, "textTemplate must not be null");
    }

    @Override
    public void send(EmailCodeMessage message) {
        SimpleMailMessage mail = new SimpleMailMessage();
        String sender = hasText(message.from()) ? message.from() : from;
        if (hasText(sender)) {
            mail.setFrom(sender);
        }
        mail.setTo(message.email());
        String subject = hasText(message.subject()) ? message.subject() : subjectTemplate;
        String text = hasText(message.textTemplate()) ? message.textTemplate() : textTemplate;
        mail.setSubject(render(subject, message.tenant(), message.code(), message.ttl()));
        mail.setText(render(text, message.tenant(), message.code(), message.ttl()));
        mailSender.send(mail);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String render(String template, String tenant, String code, Duration ttl) {
        long minutes = (ttl.toSeconds() + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE;
        return template
                .replace("{code}", code)
                .replace("{minutes}", String.valueOf(minutes))
                .replace("{tenant}", tenant == null ? "" : tenant);
    }
}
