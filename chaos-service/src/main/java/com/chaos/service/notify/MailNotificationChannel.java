package com.chaos.service.notify;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/**
 * 邮件渠道（{@code mail}），基于 Spring 的 {@link JavaMailSender}（{@code spring.mail.*} 配置 SMTP）。
 *
 * <p>属性 {@code html=true} 时正文按 HTML 发送。多个收件人放在同一封邮件的收件人列表中。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class MailNotificationChannel implements NotificationChannel {

    /**
     * 渠道名。
     */
    public static final String NAME = "mail";

    private final JavaMailSender mailSender;

    private final String from;

    /**
     * 创建邮件渠道。
     *
     * @param mailSender 邮件发送器
     * @param from 发件人地址
     */
    public MailNotificationChannel(JavaMailSender mailSender, String from) {
        this.mailSender = Objects.requireNonNull(mailSender, "mailSender must not be null");
        this.from = from;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void send(Notification notification) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            if (from != null && !from.isBlank()) {
                helper.setFrom(from);
            }
            helper.setTo(notification.recipients().toArray(String[]::new));
            helper.setSubject(notification.subject() == null ? "" : notification.subject());
            helper.setText(notification.content(), Boolean.parseBoolean(notification.attributes().get("html")));
            mailSender.send(message);
        } catch (MessagingException | MailException ex) {
            throw new NotificationException("mail notification failed: " + ex.getMessage(), ex);
        }
    }
}
