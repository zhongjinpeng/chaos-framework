package com.chaos.web.reactive.security;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMetrics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.SpringReactiveOpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;

/**
 * 响应式资源服务器解码器与内省器构建辅助类。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveResourceServerSupport {

    private ReactiveResourceServerSupport() {
    }

    /**
     * 根据响应式 JWT 配置构建带完整签名算法、过期时间、签发方及受众校验的 {@link ReactiveJwtDecoder}。
     *
     * @param jwt JWT 配置
     * @return 响应式 JWT 解码器
     */
    public static ReactiveJwtDecoder createJwtDecoder(ReactiveResourceServerSettings.Jwt jwt) {
        Objects.requireNonNull(jwt, "jwt config must not be null");
        if (jwt.getJwkSetUri() == null || jwt.getJwkSetUri().isBlank()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "响应式资源服务缺少 JWK Set 地址",
                    "chaos.security.enabled=true 且令牌模式为 JWT，但未配置 spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                    "配置 spring.security.oauth2.resourceserver.jwt.jwk-set-uri 或自定义 ReactiveJwtDecoder Bean"));
        }
        List<String> configuredAlgs = jwt.getJwsAlgorithms() == null || jwt.getJwsAlgorithms().isEmpty()
                ? List.of("RS256")
                : jwt.getJwsAlgorithms();
        NimbusReactiveJwtDecoder.JwkSetUriReactiveJwtDecoderBuilder builder =
                NimbusReactiveJwtDecoder.withJwkSetUri(jwt.getJwkSetUri().trim())
                        // 未知 kid 会触发重新拉取 JWK Set：加上最短间隔、并发合并与超时，防止伪造令牌把服务变成授权服务器的放大器。
                        .webClient(JwkSetFetchThrottle.webClient());
        for (String name : configuredAlgs) {
            SignatureAlgorithm algorithm = name == null ? null : SignatureAlgorithm.from(name.trim());
            if (algorithm == null) {
                throw new IllegalStateException(
                        "Unsupported spring.security.oauth2.resourceserver.jwt.jws-algorithms value: " + name);
            }
            builder.jwsAlgorithm(algorithm);
        }
        NimbusReactiveJwtDecoder decoder = builder.build();
        decoder.setJwtValidator(buildValidator(jwt));
        return decoder;
    }

    /**
     * 根据响应式 Opaque Token 配置构建带超时与短期本地缓存的内省器。
     *
     * @param opaque Opaque Token 配置
     * @param metrics 治理指标端口，可为 {@code null}
     * @return 带缓存与超时保护的内省器
     */
    public static ReactiveOpaqueTokenIntrospector createOpaqueTokenIntrospector(
            ReactiveResourceServerSettings.OpaqueToken opaque,
            ChaosMetrics metrics) {
        Objects.requireNonNull(opaque, "opaque config must not be null");
        if (opaque.getIntrospectionUri() == null || opaque.getIntrospectionUri().isBlank()
                || opaque.getClientId() == null || opaque.getClientId().isBlank()
                || opaque.getClientSecret() == null || opaque.getClientSecret().isBlank()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "响应式资源服务 opaque token introspection 缺少客户端凭据",
                    "已配置 spring.security.oauth2.resourceserver.opaquetoken.introspection-uri，但 client-id 或 client-secret 为空",
                    "补齐 spring.security.oauth2.resourceserver.opaquetoken.client-id 与 client-secret"));
        }
        ReactiveOpaqueTokenIntrospector remote = SpringReactiveOpaqueTokenIntrospector.withIntrospectionUri(opaque.getIntrospectionUri().trim())
                .clientId(opaque.getClientId().trim())
                .clientSecret(opaque.getClientSecret())
                .build();
        return wrapWithCacheAndTimeout(
                remote,
                opaque.getCacheTtl(),
                opaque.getCacheMaxSize(),
                opaque.getTimeout(),
                metrics);
    }

    /**
     * 为任意 {@link ReactiveOpaqueTokenIntrospector} 增加短期缓存与超时控制。
     *
     * @param delegate 实际执行远程内省的实现
     * @param cacheTtl 缓存存活时长
     * @param maxSize 最大缓存条目数
     * @param timeout 远程超时时间
     * @param metrics 治理指标端口
     * @return 包装后的响应式内省器
     */
    public static ReactiveOpaqueTokenIntrospector wrapWithCacheAndTimeout(
            ReactiveOpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            Duration timeout,
            ChaosMetrics metrics) {
        Objects.requireNonNull(delegate, "delegate must not be null");
        return new ReactiveCachingOpaqueTokenIntrospector(delegate, cacheTtl, maxSize, timeout, metrics);
    }

    private static OAuth2TokenValidator<Jwt> buildValidator(ReactiveResourceServerSettings.Jwt jwt) {
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        Duration clockSkew = jwt.getClockSkew() == null ? Duration.ofSeconds(60) : jwt.getClockSkew();
        validators.add(new JwtTimestampValidator(clockSkew));
        validators.add(token -> token.getExpiresAt() != null
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_TOKEN, "The exp claim is required", null)));
        if (jwt.getIssuerUri() != null && !jwt.getIssuerUri().isBlank()) {
            validators.add(new JwtIssuerValidator(jwt.getIssuerUri().trim()));
        }
        List<String> audiences = jwt.getAudiences() == null ? List.of() : jwt.getAudiences().stream()
                .filter(aud -> aud != null && !aud.isBlank())
                .map(String::trim)
                .toList();
        if (!audiences.isEmpty()) {
            validators.add(new JwtClaimValidator<Collection<String>>(
                    JwtClaimNames.AUD,
                    tokenAud -> tokenAud != null && tokenAud.stream().anyMatch(audiences::contains)));
        }
        return new DelegatingOAuth2TokenValidator<>(validators);
    }
}
