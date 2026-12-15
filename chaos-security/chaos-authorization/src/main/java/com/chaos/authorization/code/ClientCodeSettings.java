package com.chaos.authorization.code;

import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 按客户端的验证码配置，保存在 {@link RegisteredClient#getClientSettings()} 的自定义项中，随客户端一起持久化
 * （内存、Redis、JDBC 客户端仓储都适用）。没有配置的项回退到全局配置 {@code chaos.authorization.email.*} /
 * {@code chaos.authorization.sms.*}。
 *
 * <p>配置文件中的客户端由 {@code chaos.authorization.client.registrations.<id>.email.*} / {@code .sms.*} 写入；
 * 动态注册的客户端可在构建 {@code ClientSettings} 时用这里的键名设置。值只使用字符串与布尔值。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public final class ClientCodeSettings {

    /** 邮箱发码是否要求图形验证码（Boolean）。 */
    public static final String EMAIL_REQUIRE_CAPTCHA = "settings.chaos.email-code.require-captcha";

    /** 验证码邮件发件人（String）。 */
    public static final String EMAIL_FROM = "settings.chaos.email-code.from";

    /** 验证码邮件主题模板（String）。 */
    public static final String EMAIL_SUBJECT = "settings.chaos.email-code.subject";

    /** 验证码邮件正文模板（String）。 */
    public static final String EMAIL_TEXT_TEMPLATE = "settings.chaos.email-code.text-template";

    /** 短信发码是否要求图形验证码（Boolean）。 */
    public static final String SMS_REQUIRE_CAPTCHA = "settings.chaos.sms-code.require-captcha";

    private ClientCodeSettings() {
    }

    /**
     * 读取布尔配置。
     *
     * @param client 客户端，可为 {@code null}（匿名）
     * @param key 配置键
     * @param defaultValue 未配置时的值
     * @return 配置值
     */
    public static boolean bool(RegisteredClient client, String key, boolean defaultValue) {
        Object value = client == null ? null : client.getClientSettings().getSetting(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof String text && !text.isBlank()) {
            return Boolean.parseBoolean(text.trim());
        }
        return defaultValue;
    }

    /**
     * 读取字符串配置。
     *
     * @param client 客户端，可为 {@code null}（匿名）
     * @param key 配置键
     * @param defaultValue 未配置或为空时的值
     * @return 配置值
     */
    public static String text(RegisteredClient client, String key, String defaultValue) {
        Object value = client == null ? null : client.getClientSettings().getSetting(key);
        return value instanceof String text && !text.isBlank() ? text : defaultValue;
    }
}
