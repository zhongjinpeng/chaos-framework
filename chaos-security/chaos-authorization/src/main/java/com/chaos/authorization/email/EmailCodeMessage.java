package com.chaos.authorization.email;

import java.time.Duration;
import java.util.Objects;

/**
 * 一次邮箱验证码投递的内容。
 *
 * <p>{@code from} / {@code subject} / {@code textTemplate} 是发码客户端在
 * {@code chaos.authorization.client.registrations.<id>.email.*}（或 ClientSettings）中的覆盖值，没有覆盖时为 {@code null}，
 * 由 {@link EmailSender} 使用自己的默认值。</p>
 *
 * @param tenant 租户标识，单租户场景为空字符串
 * @param clientId 发码的 OAuth2 客户端 ID；编程式发码且没有客户端时为 {@code null}
 * @param email 规范化后的邮箱（小写、去除首尾空格）
 * @param code 明文数字验证码
 * @param ttl 验证码有效期
 * @param from 客户端覆盖的发件人，可为 {@code null}
 * @param subject 客户端覆盖的主题模板，可为 {@code null}
 * @param textTemplate 客户端覆盖的正文模板，可为 {@code null}
 * @author Michael
 * @since 4.3.0
 */
public record EmailCodeMessage(
        String tenant,
        String clientId,
        String email,
        String code,
        Duration ttl,
        String from,
        String subject,
        String textTemplate) {

    /**
     * 校验必填项。
     */
    public EmailCodeMessage {
        tenant = tenant == null ? "" : tenant;
        Objects.requireNonNull(email, "email must not be null");
        Objects.requireNonNull(code, "code must not be null");
        Objects.requireNonNull(ttl, "ttl must not be null");
    }
}
