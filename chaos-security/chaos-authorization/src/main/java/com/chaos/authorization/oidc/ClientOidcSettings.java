package com.chaos.authorization.oidc;

import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 写在 {@code ClientSettings} 里的 OIDC 自定义项，随客户端持久化。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class ClientOidcSettings {

    /**
     * 后端通道登出通知地址（OIDC 的 {@code backchannel_logout_uri}）。必须是 https 地址，本机回环地址可以用 http。
     */
    public static final String BACKCHANNEL_LOGOUT_URI = "settings.chaos.oidc.backchannel-logout-uri";

    private ClientOidcSettings() {
    }

    /**
     * 读取客户端登记的后端通道登出通知地址。
     *
     * @param client 客户端，可为 {@code null}
     * @return 通知地址；未登记时返回空字符串
     */
    public static String backchannelLogoutUri(RegisteredClient client) {
        if (client == null || client.getClientSettings() == null) {
            return "";
        }
        Object value = client.getClientSettings().getSetting(BACKCHANNEL_LOGOUT_URI);
        return value instanceof String text ? text.trim() : "";
    }
}
