package com.chaos.gateway.security;

import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.security.api.token.TokenIntrospectionCache;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import reactor.core.publisher.Mono;

/**
 * 带超时与短期缓存的 opaque token introspector 装饰器。
 *
 * <p>未加缓存时网关每个请求都会远程调用授权服务器，授权服务器变慢会直接拖垮网关连接池；
 * 未设超时时一次慢调用会一直占用连接。本装饰器：</p>
 * <ul>
 *     <li>对 introspection 调用设置整体超时（未配置时 5 秒）；</li>
 *     <li>成功结果缓存策略由 chaos-security-api 的 {@link TokenIntrospectionCache} 统一实现，与资源服务器侧一致；</li>
 *     <li>授权服务器判定无效的 token 进入短期负缓存，同一 token 的并发未命中请求合并为一次远程调用，
 *     防止随机 Bearer 值把网关变成 introspection 端点的放大器（鉴权排在限流之前，失败请求不受限流约束）。</li>
 * </ul>
 *
 * <p>一致性说明：token 被撤销后，最多在 {@code cacheTtl} 时间内仍可能通过网关校验。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class CachingReactiveOpaqueTokenIntrospector implements ReactiveOpaqueTokenIntrospector {

    private final ReactiveOpaqueTokenIntrospector delegate;

    private final Duration timeout;

    /**
     * 未配置（或配置为 0、负数）远程调用超时时使用的默认超时。
     */
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private final TokenIntrospectionCache<OAuth2AuthenticatedPrincipal> cache;

    private final Map<String, Mono<OAuth2AuthenticatedPrincipal>> inFlight = new ConcurrentHashMap<>();

    /**
     * 创建带缓存和超时的 introspector。
     *
     * @param delegate 实际执行远程 introspection 的实现
     * @param cacheTtl 缓存时长，0 或负数表示不缓存
     * @param maxSize 缓存最大条目数
     * @param timeout 远程调用超时，null、0 或负数时使用 5 秒
     */
    public CachingReactiveOpaqueTokenIntrospector(
            ReactiveOpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            Duration timeout) {
        this(delegate, cacheTtl, maxSize, timeout, Clock.systemUTC(), null);
    }

    /**
     * 创建带缓存、超时和指标上报的 introspector。
     *
     * @param delegate 实际执行远程 introspection 的实现
     * @param cacheTtl 缓存时长，0 或负数表示不缓存
     * @param maxSize 缓存最大条目数
     * @param timeout 远程调用超时，null、0 或负数时使用 5 秒
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public CachingReactiveOpaqueTokenIntrospector(
            ReactiveOpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            Duration timeout,
            ChaosMetrics metrics) {
        this(delegate, cacheTtl, maxSize, timeout, Clock.systemUTC(), metrics);
    }

    CachingReactiveOpaqueTokenIntrospector(
            ReactiveOpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            Duration timeout,
            Clock clock) {
        this(delegate, cacheTtl, maxSize, timeout, clock, null);
    }

    CachingReactiveOpaqueTokenIntrospector(
            ReactiveOpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            Duration timeout,
            Clock clock,
            ChaosMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate);
        this.timeout = timeout == null || timeout.isZero() || timeout.isNegative() ? DEFAULT_TIMEOUT : timeout;
        this.cache = new TokenIntrospectionCache<>(cacheTtl, maxSize, clock, metrics);
    }

    @Override
    public Mono<OAuth2AuthenticatedPrincipal> introspect(String token) {
        return Mono.defer(() -> {
            TokenIntrospectionCache.Lookup<OAuth2AuthenticatedPrincipal> lookup = cache.lookup(token);
            if (lookup.hit()) {
                return Mono.just(lookup.principal());
            }
            if (lookup.knownInvalid()) {
                return Mono.error(new BadOpaqueTokenException("Provided token isn't active"));
            }
            return inFlight.computeIfAbsent(lookup.key(), ignored -> remote(lookup, token));
        });
    }

    /**
     * 构造一次共享的远程调用：多个并发订阅者共用同一个结果，结束后从 in-flight 表移除。
     *
     * <p>始终带超时（未配置时用 {@link #DEFAULT_TIMEOUT}）：否则远端挂起时 in-flight 条目永不移除，
     * 同一 token 的后续请求都会挂在同一个调用上。</p>
     */
    private Mono<OAuth2AuthenticatedPrincipal> remote(
            TokenIntrospectionCache.Lookup<OAuth2AuthenticatedPrincipal> lookup, String token) {
        String key = lookup.key();
        AtomicReference<Mono<OAuth2AuthenticatedPrincipal>> holder = new AtomicReference<>();
        Mono<OAuth2AuthenticatedPrincipal> shared = Mono.defer(() -> {
                    cache.recordMiss();
                    return delegate.introspect(token);
                })
                .timeout(timeout)
                .doOnNext(principal -> cache.put(lookup, principal, expiresAt(principal)))
                .doOnError(BadOpaqueTokenException.class, ex -> cache.markInvalid(lookup))
                .doFinally(signal -> inFlight.remove(key, holder.get()))
                .cache();
        holder.set(shared);
        return shared;
    }

    /**
     * 主动剔除指定令牌缓存。
     *
     * @param token 原始令牌
     */
    public void evict(String token) {
        cache.evict(token);
    }

    /**
     * 清空全部令牌缓存。
     */
    public void clear() {
        cache.clear();
    }

    /**
     * 返回当前缓存条目数，仅用于测试和监控。
     */
    int cacheSize() {
        return cache.size();
    }

    private static Instant expiresAt(OAuth2AuthenticatedPrincipal principal) {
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
