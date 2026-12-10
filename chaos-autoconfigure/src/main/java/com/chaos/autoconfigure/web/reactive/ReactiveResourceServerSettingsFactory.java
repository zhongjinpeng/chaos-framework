package com.chaos.autoconfigure.web.reactive;

import com.chaos.autoconfigure.security.ChaosResourceServerProperties;
import com.chaos.web.reactive.security.ReactiveResourceServerSettings;
import java.util.List;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * 从统一配置键组装 WebFlux 资源服务器认证参数。
 *
 * <p>鉴权开关与匿名路径读 {@code chaos.security.enabled} / {@code chaos.security.permit-all}（与 Servlet 共用），
 * 令牌地址与凭据读 {@code spring.security.oauth2.resourceserver.*}，Chaos 扩展读 {@code chaos.security.token.*}。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
final class ReactiveResourceServerSettingsFactory {

    private static final List<String> DEFAULT_PERMIT_ALL = List.of("/actuator/health/**");

    private static final String JWT_PREFIX = "spring.security.oauth2.resourceserver.jwt.";

    private static final String OPAQUE_PREFIX = "spring.security.oauth2.resourceserver.opaquetoken.";

    /** 与 Spring Boot {@code OAuth2ResourceServerProperties.Jwt#jwsAlgorithms} 的默认值一致。 */
    private static final List<String> DEFAULT_JWS_ALGORITHMS = List.of("RS256");

    private ReactiveResourceServerSettingsFactory() {
    }

    /**
     * 组装认证参数。
     *
     * @param environment Spring 环境
     * @param token {@code chaos.security.token.*}
     * @return 认证参数
     */
    static ReactiveResourceServerSettings create(
            Environment environment,
            ChaosResourceServerProperties token) {
        Binder binder = Binder.get(environment);
        ReactiveResourceServerSettings settings = new ReactiveResourceServerSettings();
        settings.setEnabled(binder.bind("chaos.security.enabled", Boolean.class).orElse(Boolean.TRUE));
        settings.setPermitAll(binder.bind("chaos.security.permit-all", Bindable.listOf(String.class))
                .orElse(DEFAULT_PERMIT_ALL));
        settings.setTokenType(token.getType() == ChaosResourceServerProperties.TokenType.OPAQUE
                ? ReactiveResourceServerSettings.TokenType.OPAQUE
                : ReactiveResourceServerSettings.TokenType.JWT);

        ReactiveResourceServerSettings.Jwt jwt = settings.getJwt();
        // 直接读取 Spring Boot 标准键，不依赖 spring-boot-security-oauth2-resource-server：
        // 该模块会连带引入 spring-security-config 并激活 Boot 默认的 SecurityWebFilterChain
        jwt.setJwkSetUri(binder.bind(JWT_PREFIX + "jwk-set-uri", String.class).orElse(null));
        jwt.setIssuerUri(binder.bind(JWT_PREFIX + "issuer-uri", String.class).orElse(null));
        jwt.setAudiences(binder.bind(JWT_PREFIX + "audiences", Bindable.listOf(String.class)).orElse(List.of()));
        jwt.setJwsAlgorithms(binder.bind(JWT_PREFIX + "jws-algorithms", Bindable.listOf(String.class))
                .orElse(DEFAULT_JWS_ALGORITHMS));
        jwt.setClockSkew(token.getJwt().getClockSkew());
        jwt.setRevocationCheckEnabled(token.getJwt().isRevocationCheckEnabled());
        jwt.setRevocationFailOpen(token.getJwt().isRevocationFailOpen());

        ReactiveResourceServerSettings.OpaqueToken opaque = settings.getOpaqueToken();
        opaque.setIntrospectionUri(binder.bind(OPAQUE_PREFIX + "introspection-uri", String.class).orElse(null));
        opaque.setClientId(binder.bind(OPAQUE_PREFIX + "client-id", String.class).orElse(null));
        opaque.setClientSecret(binder.bind(OPAQUE_PREFIX + "client-secret", String.class).orElse(null));
        opaque.setCacheTtl(token.getOpaque().getCacheTtl());
        opaque.setCacheMaxSize(token.getOpaque().getCacheMaxSize());
        opaque.setTimeout(token.getOpaque().getReadTimeout());
        return settings;
    }
}
