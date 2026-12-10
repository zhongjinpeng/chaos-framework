package com.chaos.autoconfigure.gateway;

import com.chaos.autoconfigure.security.ChaosResourceServerProperties;
import com.chaos.gateway.config.GatewaySharedSettings;
import java.util.List;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * 从统一配置键组装网关共享运行参数。
 *
 * <p>网关不再定义自己的令牌、鉴权开关与可信代理配置：鉴权开关读 {@code chaos.security.enabled}，令牌校验读
 * {@code spring.security.oauth2.resourceserver.*} 与 {@code chaos.security.token.*}，可信代理读
 * {@code chaos.web.forwarding.trusted-proxies}，与 Servlet / WebFlux 资源服务保持一致。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
final class GatewaySharedSettingsBinder {

    private static final String JWT_PREFIX = "spring.security.oauth2.resourceserver.jwt.";

    private static final String OPAQUE_PREFIX = "spring.security.oauth2.resourceserver.opaquetoken.";

    /** 与 Spring Boot {@code OAuth2ResourceServerProperties.Jwt#jwsAlgorithms} 的默认值一致。 */
    private static final List<String> DEFAULT_JWS_ALGORITHMS = List.of("RS256");

    private GatewaySharedSettingsBinder() {
    }

    /**
     * 按当前环境填充共享运行参数。
     *
     * @param environment Spring 环境
     * @param settings 待填充的网关共享参数
     */
    static void bind(Environment environment, GatewaySharedSettings settings) {
        Binder binder = Binder.get(environment);
        settings.setAuthEnabled(binder.bind("chaos.security.enabled", Boolean.class).orElse(Boolean.TRUE));
        settings.setTrustedProxies(binder.bind("chaos.web.forwarding.trusted-proxies", Bindable.listOf(String.class))
                .orElseGet(List::of));
        ChaosResourceServerProperties token = binder.bind("chaos.security.token", ChaosResourceServerProperties.class)
                .orElseGet(ChaosResourceServerProperties::new);
        settings.setTokenType(token.getType() == ChaosResourceServerProperties.TokenType.OPAQUE
                ? GatewaySharedSettings.TokenType.OPAQUE
                : GatewaySharedSettings.TokenType.JWT);

        GatewaySharedSettings.Jwt jwt = settings.getJwt();
        // 直接读取 Spring Boot 标准键，不要求类路径上有 spring-boot-security-oauth2-resource-server
        jwt.setJwkSetUri(binder.bind(JWT_PREFIX + "jwk-set-uri", String.class).orElse(null));
        jwt.setIssuerUri(binder.bind(JWT_PREFIX + "issuer-uri", String.class).orElse(null));
        jwt.setAudiences(binder.bind(JWT_PREFIX + "audiences", Bindable.listOf(String.class)).orElse(List.of()));
        jwt.setJwsAlgorithms(binder.bind(JWT_PREFIX + "jws-algorithms", Bindable.listOf(String.class))
                .orElse(DEFAULT_JWS_ALGORITHMS));
        jwt.setClockSkew(token.getJwt().getClockSkew());
        jwt.setRevocationCheckEnabled(token.getJwt().isRevocationCheckEnabled());
        jwt.setRevocationFailOpen(token.getJwt().isRevocationFailOpen());

        GatewaySharedSettings.OpaqueToken opaque = settings.getOpaqueToken();
        opaque.setIntrospectionUri(binder.bind(OPAQUE_PREFIX + "introspection-uri", String.class).orElse(null));
        opaque.setClientId(binder.bind(OPAQUE_PREFIX + "client-id", String.class).orElse(null));
        opaque.setClientSecret(binder.bind(OPAQUE_PREFIX + "client-secret", String.class).orElse(null));
        opaque.setCacheTtl(token.getOpaque().getCacheTtl());
        opaque.setCacheMaxSize(token.getOpaque().getCacheMaxSize());
        opaque.setTimeout(token.getOpaque().getReadTimeout());
    }
}
