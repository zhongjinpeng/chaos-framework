package com.chaos.service.notify;

import com.chaos.core.annotation.Beta;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一条待发送的通知。
 *
 * @param channel 渠道名：{@code mail}、{@code webhook} 或业务注册的渠道（如 {@code sms}）
 * @param recipients 接收方：邮件为邮箱地址，webhook 为配置中的端点名，短信为手机号
 * @param subject 标题；短信等无标题渠道忽略
 * @param content 正文
 * @param attributes 渠道扩展参数，如邮件 {@code html=true}、短信模板参数
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record Notification(
        String channel,
        List<String> recipients,
        String subject,
        String content,
        Map<String, String> attributes
) {

    /**
     * 校验必填字段。
     */
    public Notification {
        if (channel == null || channel.isBlank()) {
            throw new IllegalArgumentException("channel must not be blank");
        }
        recipients = List.copyOf(Objects.requireNonNull(recipients, "recipients must not be null"));
        if (recipients.isEmpty()) {
            throw new IllegalArgumentException("recipients must not be empty");
        }
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
