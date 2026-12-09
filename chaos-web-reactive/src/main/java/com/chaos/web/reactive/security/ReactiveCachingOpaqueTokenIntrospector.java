package com.chaos.web.reactive.security;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.security.api.token.TokenIntrospectionCache;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import reactor.core.publisher.Mono;

/**
 * 带短期本地缓存与超时控制的响应式 opaque token 内省器。
 *
 * <p>缓存命中时不访问授权服务器；{@link #evict(String)} 供 {@link ReactiveBearerAuthenticationWebFilter}
 * 在 token 命中撤销黑名单时剔除缓存，避免已撤销 token 在缓存 TTL 内继续通过。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveCachingOpaqueTokenIntrospector implements ReactiveOpaqueTokenIntrospector {

    private final ReactiveOpaqueTokenIntrospector delegate;

    private final TokenIntrospectionCache<OAuth2AuthenticatedPrincipal> cache;

    private final Duration timeout;

    private final ChaosMetrics metrics;

    /**
     * 创建带缓存与超时控制的内省器。
     *
     * @param delegate 实际执行远程内省的实现
     * @param cacheTtl 缓存存活时长，为空或非正数时关闭缓存
     * @param maxSize 最大缓存条目数
     * @param timeout 远程超时时间，为空或非正数时不设超时
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public ReactiveCachingOpaqueTokenIntrospector(
            ReactiveOpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            Duration timeout,
            ChaosMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.cache = new TokenIntrospectionCache<>(cacheTtl, maxSize, Clock.systemUTC());
        this.timeout = timeout;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    @Override
    public Mono<OAuth2AuthenticatedPrincipal> introspect(String token) {
        if (cache.enabled()) {
            Optional<OAuth2AuthenticatedPrincipal> cached = cache.get(token);
            if (cached.isPresent()) {
                metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "hit");
                return Mono.just(cached.get());
            }
            metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "miss");
        }
        Mono<OAuth2AuthenticatedPrincipal> call = delegate.introspect(token);
        if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
            call = call.timeout(timeout);
        }
        if (!cache.enabled()) {
            return call;
        }
        return call.doOnNext(principal -> cache.put(token, principal, extractExpiresAt(principal)));
    }

    /**
     * 从本地缓存中剔除指定 token。
     *
     * @param token 原始 token
     */
    public void evict(String token) {
        cache.evict(token);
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
