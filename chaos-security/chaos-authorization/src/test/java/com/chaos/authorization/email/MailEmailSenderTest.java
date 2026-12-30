package com.chaos.authorization.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

/**
 * {@link MailEmailSender} 单元测试。
 *
 * @author Michael
 * @since 4.3.0
 */
class MailEmailSenderTest {

    @Test
    void shouldRenderTemplatesAndSendPlainTextMail() {
        MailSender mailSender = mock(MailSender.class);
        MailEmailSender sender = new MailEmailSender(mailSender, "noreply@example.com",
                "[{tenant}] 登录验证码", "验证码 {code}，{minutes} 分钟内有效");

        sender.send(new EmailCodeMessage("t1", "web", "alice@example.com", "123456", Duration.ofSeconds(90),
                null, null, null));

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        SimpleMailMessage message = captor.getValue();
        assertThat(message.getFrom()).isEqualTo("noreply@example.com");
        assertThat(message.getTo()).containsExactly("alice@example.com");
        assertThat(message.getSubject()).isEqualTo("[t1] 登录验证码");
        assertThat(message.getText()).isEqualTo("验证码 123456，2 分钟内有效");
    }

    @Test
    void shouldPreferClientOverrides() {
        MailSender mailSender = mock(MailSender.class);
        MailEmailSender sender = new MailEmailSender(mailSender, "noreply@example.com", "登录验证码", "验证码 {code}");

        sender.send(new EmailCodeMessage("t1", "sandbox", "alice@example.com", "123456", Duration.ofMinutes(5),
                "noreply@sandbox.example.com", "【示例商城】登录验证码", "【示例商城】验证码 {code}，{minutes} 分钟内有效"));

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        SimpleMailMessage message = captor.getValue();
        assertThat(message.getFrom()).isEqualTo("noreply@sandbox.example.com");
        assertThat(message.getSubject()).isEqualTo("【示例商城】登录验证码");
        assertThat(message.getText()).isEqualTo("【示例商城】验证码 123456，5 分钟内有效");
    }
}
