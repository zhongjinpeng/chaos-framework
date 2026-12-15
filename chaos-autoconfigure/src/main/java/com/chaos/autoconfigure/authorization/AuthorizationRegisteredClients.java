package com.chaos.autoconfigure.authorization;

import com.chaos.authorization.code.ClientCodeSettings;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.core.RegisteredClientIds;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.util.StringUtils;

/**
 * Builds registered clients from Chaos authorization properties.
 *
 * @author Michael
 * @since 1.0.0
 */
final class AuthorizationRegisteredClients {

    private AuthorizationRegisteredClients() {
    }

    static List<RegisteredClient> configured(ChaosAuthorizationProperties properties) {
        Map<String, ChaosAuthorizationProperties.ClientRegistration> registrations =
                properties.getClient().getRegistrations();
        if (registrations.isEmpty()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "授权服务器未配置任何 OAuth2 客户端",
                    "chaos.authorization.client.registrations 至少需要配置一个 OAuth 客户端",
                    "配置 chaos.authorization.client.registrations.<clientId>.secret 等客户端注册信息"));
        }
        return registrations.entrySet().stream()
                .map(entry -> configuredClient(entry, properties))
                .toList();
    }

    /**
     * 配置文件中是否有客户端声明了指定授权类型。
     *
     * <p>只看 {@code chaos.authorization.client.registrations}：运行期动态注册（Redis / JDBC 中新增）的客户端不在其中，
     * 依据它做的只是启动期检查，不决定授权类型能否使用。</p>
     *
     * @param properties 授权服务器配置
     * @param grantType 授权类型，如 {@code email_code}
     * @return 至少一个客户端声明时返回 {@code true}
     */
    static boolean anyConfiguredClientDeclares(ChaosAuthorizationProperties properties, String grantType) {
        return properties.getClient().getRegistrations().values().stream()
                .filter(registration -> registration.getGrantTypes() != null)
                .flatMap(registration -> Arrays.stream(registration.getGrantTypes()))
                .anyMatch(declared -> declared != null && grantType.equals(declared.trim()));
    }

    private static RegisteredClient configuredClient(
            Map.Entry<String, ChaosAuthorizationProperties.ClientRegistration> entry,
            ChaosAuthorizationProperties properties) {
        ChaosAuthorizationProperties.ClientRegistration registration = entry.getValue();
        String clientId = StringUtils.hasText(registration.getClientId())
                ? registration.getClientId().trim()
                : entry.getKey();
        RegisteredClient.Builder builder = RegisteredClient.withId(RegisteredClientIds.stableId(clientId))
                .clientId(clientId)
                .clientSecret(registration.getSecret());
        Arrays.stream(registration.getAuthenticationMethods())
                .map(ClientAuthenticationMethod::new)
                .forEach(builder::clientAuthenticationMethod);
        Arrays.stream(registration.getGrantTypes())
                .map(AuthorizationGrantType::new)
                .forEach(builder::authorizationGrantType);
        Arrays.stream(registration.getScopes()).forEach(builder::scope);
        return builder
                .clientSettings(clientSettings(registration))
                .tokenSettings(tokenSettings(properties))
                .build();
    }

    /**
     * 按客户端的验证码配置写入 ClientSettings 自定义项，随客户端持久化到 Redis / JDBC 客户端仓储。
     */
    static ClientSettings clientSettings(ChaosAuthorizationProperties.ClientRegistration registration) {
        ClientSettings.Builder builder = ClientSettings.builder().requireAuthorizationConsent(false);
        ChaosAuthorizationProperties.ClientEmailCode email = registration.getEmail();
        if (email.getRequireCaptcha() != null) {
            builder.setting(ClientCodeSettings.EMAIL_REQUIRE_CAPTCHA, email.getRequireCaptcha());
        }
        putText(builder, ClientCodeSettings.EMAIL_FROM, email.getFrom());
        putText(builder, ClientCodeSettings.EMAIL_SUBJECT, email.getSubject());
        putText(builder, ClientCodeSettings.EMAIL_TEXT_TEMPLATE, email.getTextTemplate());
        if (registration.getSms().getRequireCaptcha() != null) {
            builder.setting(ClientCodeSettings.SMS_REQUIRE_CAPTCHA, registration.getSms().getRequireCaptcha());
        }
        return builder.build();
    }

    private static void putText(ClientSettings.Builder builder, String key, String value) {
        if (StringUtils.hasText(value)) {
            builder.setting(key, value);
        }
    }

    private static TokenSettings tokenSettings(ChaosAuthorizationProperties properties) {
        OAuth2TokenFormat accessTokenFormat = properties.getToken().getType()
                == ChaosAuthorizationProperties.TokenType.REDIS
                ? OAuth2TokenFormat.REFERENCE
                : OAuth2TokenFormat.SELF_CONTAINED;
        return TokenSettings.builder()
                .accessTokenTimeToLive(properties.getAccessTokenTtl())
                .accessTokenFormat(accessTokenFormat)
                .refreshTokenTimeToLive(properties.getRefreshTokenTtl())
                .reuseRefreshTokens(properties.isReuseRefreshTokens())
                .build();
    }
}
