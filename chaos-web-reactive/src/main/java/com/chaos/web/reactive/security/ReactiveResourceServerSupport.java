package com.chaos.web.reactive.security;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.security.api.token.TokenIntrospectionCache;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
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
import org.springframework.security.oauth2.server.resource.introspection.NimbusReactiveOpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import reactor.core.publisher.Mono;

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
    public static ReactiveJwtDecoder createJwtDecoder(ChaosWebReactiveProperties.Jwt jwt) {
        Objects.requireNonNull(jwt, "jwt config must not be null");
        if (jwt.getJwkSetUri() == null || jwt.getJwkSetUri().isBlank()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "响应式资源服务缺少 JWK Set 地址",
                    "已启用 chaos.web.reactive.security 且未配置 jwk-set-uri",
                    "配置 chaos.web.reactive.security.jwt.jwk-set-uri 或自定义 ReactiveJwtDecoder Bean"));
        }
        List<String> configuredAlgs = jwt.getJwsAlgorithms() == null || jwt.getJwsAlgorithms().isEmpty()
                ? List.of("RS256")
                : jwt.getJwsAlgorithms();
        NimbusReactiveJwtDecoder.JwkSetUriReactiveJwtDecoderBuilder builder =
                NimbusReactiveJwtDecoder.withJwkSetUri(jwt.getJwkSetUri().trim());
        for (String name : configuredAlgs) {
            SignatureAlgorithm algorithm = name == null ? null : SignatureAlgorithm.from(name.trim());
            if (algorithm == null) {
                throw new IllegalStateException(
                        "Unsupported chaos.web.reactive.security.jwt.jws-algorithms value: " + name);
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
            ChaosWebReactiveProperties.OpaqueToken opaque,
            ChaosMetrics metrics) {
        Objects.requireNonNull(opaque, "opaque config must not be null");
        if (opaque.getIntrospectionUri() == null || opaque.getIntrospectionUri().isBlank()
                || opaque.getClientId() == null || opaque.getClientId().isBlank()
                || opaque.getClientSecret() == null || opaque.getClientSecret().isBlank()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "响应式资源服务 opaque token introspection 缺少客户端凭据",
                    "已配置 chaos.web.reactive.security.opaque-token.introspection-uri，但 client-id 或 client-secret 为空",
                    "补齐 chaos.web.reactive.security.opaque-token.client-id 与 client-secret"));
        }
        ReactiveOpaqueTokenIntrospector remote = new NimbusReactiveOpaqueTokenIntrospector(
                opaque.getIntrospectionUri().trim(),
                opaque.getClientId().trim(),
                opaque.getClientSecret());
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
        ChaosMetrics effectiveMetrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        TokenIntrospectionCache<OAuth2AuthenticatedPrincipal> cache =
                new TokenIntrospectionCache<>(cacheTtl, maxSize, Clock.systemUTC());
        return token -> {
            if (cache.enabled()) {
                Optional<OAuth2AuthenticatedPrincipal> cached = cache.get(token);
                if (cached.isPresent()) {
                    effectiveMetrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE,
                            ChaosMeterNames.TAG_OUTCOME, "hit");
                    return Mono.just(cached.get());
                }
                effectiveMetrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE,
                        ChaosMeterNames.TAG_OUTCOME, "miss");
            }
            Mono<OAuth2AuthenticatedPrincipal> call = delegate.introspect(token);
            if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
                call = call.timeout(timeout);
            }
            if (!cache.enabled()) {
                return call;
            }
            return call.doOnNext(principal -> cache.put(token, principal, extractExpiresAt(principal)));
        };
    }

    private static OAuth2TokenValidator<Jwt> buildValidator(ChaosWebReactiveProperties.Jwt jwt) {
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

    private static Instant extractExpiresAt(OAuth2AuthenticatedPrincipal principal) {
        Object exp = principal.getAttributes().get(OAuth2TokenIntrospectionClaimNames.EXP);
        if (exp instanceof Instant instant) {
            return instant;
        }
        if (exp instanceof Number number) {
            return Instant.ofEpochSecond(number.longValue());
        }
        return null;
    }
}
