package com.chaos.autoconfigure.gateway;

import com.chaos.autoconfigure.security.ChaosResourceServerProperties;
import com.chaos.gateway.config.GatewaySharedSettings;
import java.util.List;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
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
        OAuth2ResourceServerProperties standard = binder
                .bind("spring.security.oauth2.resourceserver", OAuth2ResourceServerProperties.class)
                .orElseGet(OAuth2ResourceServerProperties::new);
        settings.setTokenType(token.getType() == ChaosResourceServerProperties.TokenType.OPAQUE
                ? GatewaySharedSettings.TokenType.OPAQUE
                : GatewaySharedSettings.TokenType.JWT);

        GatewaySharedSettings.Jwt jwt = settings.getJwt();
        OAuth2ResourceServerProperties.Jwt standardJwt = standard.getJwt();
        jwt.setJwkSetUri(standardJwt.getJwkSetUri());
        jwt.setIssuerUri(standardJwt.getIssuerUri());
        jwt.setAudiences(standardJwt.getAudiences());
        jwt.setJwsAlgorithms(standardJwt.getJwsAlgorithms());
        jwt.setClockSkew(token.getJwt().getClockSkew());
        jwt.setRevocationCheckEnabled(token.getJwt().isRevocationCheckEnabled());
        jwt.setRevocationFailOpen(token.getJwt().isRevocationFailOpen());

        GatewaySharedSettings.OpaqueToken opaque = settings.getOpaqueToken();
        OAuth2ResourceServerProperties.Opaquetoken standardOpaque = standard.getOpaquetoken();
        opaque.setIntrospectionUri(standardOpaque.getIntrospectionUri());
        opaque.setClientId(standardOpaque.getClientId());
        opaque.setClientSecret(standardOpaque.getClientSecret());
        opaque.setCacheTtl(token.getOpaque().getCacheTtl());
        opaque.setCacheMaxSize(token.getOpaque().getCacheMaxSize());
        opaque.setTimeout(token.getOpaque().getReadTimeout());
    }
}
