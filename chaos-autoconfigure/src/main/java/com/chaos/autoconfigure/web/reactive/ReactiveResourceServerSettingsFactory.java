package com.chaos.autoconfigure.web.reactive;

import com.chaos.autoconfigure.security.ChaosResourceServerProperties;
import com.chaos.web.reactive.security.ReactiveResourceServerSettings;
import java.util.List;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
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

    private ReactiveResourceServerSettingsFactory() {
    }

    /**
     * 组装认证参数。
     *
     * @param environment Spring 环境
     * @param token {@code chaos.security.token.*}
     * @param standard {@code spring.security.oauth2.resourceserver.*}
     * @return 认证参数
     */
    static ReactiveResourceServerSettings create(
            Environment environment,
            ChaosResourceServerProperties token,
            OAuth2ResourceServerProperties standard) {
        Binder binder = Binder.get(environment);
        ReactiveResourceServerSettings settings = new ReactiveResourceServerSettings();
        settings.setEnabled(binder.bind("chaos.security.enabled", Boolean.class).orElse(Boolean.TRUE));
        settings.setPermitAll(binder.bind("chaos.security.permit-all", Bindable.listOf(String.class))
                .orElse(DEFAULT_PERMIT_ALL));
        settings.setTokenType(token.getType() == ChaosResourceServerProperties.TokenType.OPAQUE
                ? ReactiveResourceServerSettings.TokenType.OPAQUE
                : ReactiveResourceServerSettings.TokenType.JWT);

        ReactiveResourceServerSettings.Jwt jwt = settings.getJwt();
        OAuth2ResourceServerProperties.Jwt standardJwt = standard.getJwt();
        jwt.setJwkSetUri(standardJwt.getJwkSetUri());
        jwt.setIssuerUri(standardJwt.getIssuerUri());
        jwt.setAudiences(standardJwt.getAudiences());
        jwt.setJwsAlgorithms(standardJwt.getJwsAlgorithms());
        jwt.setClockSkew(token.getJwt().getClockSkew());
        jwt.setRevocationCheckEnabled(token.getJwt().isRevocationCheckEnabled());
        jwt.setRevocationFailOpen(token.getJwt().isRevocationFailOpen());

        ReactiveResourceServerSettings.OpaqueToken opaque = settings.getOpaqueToken();
        OAuth2ResourceServerProperties.Opaquetoken standardOpaque = standard.getOpaquetoken();
        opaque.setIntrospectionUri(standardOpaque.getIntrospectionUri());
        opaque.setClientId(standardOpaque.getClientId());
        opaque.setClientSecret(standardOpaque.getClientSecret());
        opaque.setCacheTtl(token.getOpaque().getCacheTtl());
        opaque.setCacheMaxSize(token.getOpaque().getCacheMaxSize());
        opaque.setTimeout(token.getOpaque().getReadTimeout());
        return settings;
    }
}
