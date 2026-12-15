package com.chaos.security.oauth2;

import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.security.api.token.TokenIntrospectionCache;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;

/**
 * 资源服务器侧带短期缓存的 opaque token introspector 装饰器。
 *
 * <p>未加缓存时每个业务请求都会同步调用授权服务器 introspection 端点，授权服务器抖动会直接放大为
 * 所有资源服务的延迟和线程占用。缓存策略由 chaos-security-api 的 {@link TokenIntrospectionCache} 统一实现，
 * 与网关侧 {@code CachingReactiveOpaqueTokenIntrospector} 完全一致。</p>
 *
 * <p>授权服务器判定无效的 token 进入短期负缓存；同一 token 的并发未命中请求合并为一次远程调用。
 * 两者用来挡住"随机 Bearer 值刷 introspection"的放大：鉴权失败的请求排在限流之前，不受业务限流约束。</p>
 *
 * <p>远程调用超时不在本类处理，由构造 delegate 时使用的 HTTP 客户端连接/读取超时保证。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class CachingOpaqueTokenIntrospector implements OpaqueTokenIntrospector {

    private final OpaqueTokenIntrospector delegate;

    private final TokenIntrospectionCache<OAuth2AuthenticatedPrincipal> cache;

    private final Map<String, CompletableFuture<OAuth2AuthenticatedPrincipal>> inFlight = new ConcurrentHashMap<>();

    /**
     * 创建带缓存的 introspector。
     *
     * @param delegate 实际执行远程 introspection 的实现
     * @param cacheTtl 缓存时长，null、0 或负数表示不缓存
     * @param maxSize 缓存最大条目数
     */
    public CachingOpaqueTokenIntrospector(OpaqueTokenIntrospector delegate, Duration cacheTtl, int maxSize) {
        this(delegate, cacheTtl, maxSize, Clock.systemUTC(), NoopChaosMetrics.instance());
    }

    /**
     * 创建带缓存并上报命中率指标的 introspector。
     *
     * @param delegate 实际执行远程 introspection 的实现
     * @param cacheTtl 缓存时长，null、0 或负数表示不缓存
     * @param maxSize 缓存最大条目数
     * @param metrics 治理指标上报器，为 {@code null} 时降级为空实现
     */
    public CachingOpaqueTokenIntrospector(
            OpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            ChaosMetrics metrics) {
        this(delegate, cacheTtl, maxSize, Clock.systemUTC(), metrics);
    }

    CachingOpaqueTokenIntrospector(OpaqueTokenIntrospector delegate, Duration cacheTtl, int maxSize, Clock clock) {
        this(delegate, cacheTtl, maxSize, clock, NoopChaosMetrics.instance());
    }

    /**
     * 创建可注入自定义时钟与治理指标的带缓存 introspector。
     *
     * @param delegate 实际执行远程 introspection 的实现
     * @param cacheTtl 缓存时长
     * @param maxSize 缓存最大条目数
     * @param clock 时钟
     * @param metrics 治理指标上报器
     */
    public CachingOpaqueTokenIntrospector(
            OpaqueTokenIntrospector delegate,
            Duration cacheTtl,
            int maxSize,
            Clock clock,
            ChaosMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.cache = new TokenIntrospectionCache<>(
                cacheTtl,
                maxSize,
                clock == null ? Clock.systemUTC() : clock,
                metrics == null ? NoopChaosMetrics.instance() : metrics);
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        TokenIntrospectionCache.Lookup<OAuth2AuthenticatedPrincipal> lookup = cache.lookup(token);
        if (lookup.hit()) {
            return lookup.principal();
        }
        if (lookup.knownInvalid()) {
            throw new BadOpaqueTokenException("Provided token isn't active");
        }
        CompletableFuture<OAuth2AuthenticatedPrincipal> mine = new CompletableFuture<>();
        CompletableFuture<OAuth2AuthenticatedPrincipal> running = inFlight.putIfAbsent(lookup.key(), mine);
        if (running != null) {
            return await(running);
        }
        try {
            cache.recordMiss();
            OAuth2AuthenticatedPrincipal principal = delegate.introspect(token);
            cache.put(lookup, principal, expiresAt(principal));
            mine.complete(principal);
            return principal;
        } catch (BadOpaqueTokenException ex) {
            cache.markInvalid(lookup);
            mine.completeExceptionally(ex);
            throw ex;
        } catch (RuntimeException | Error ex) {
            mine.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlight.remove(lookup.key(), mine);
        }
    }

    private static OAuth2AuthenticatedPrincipal await(CompletableFuture<OAuth2AuthenticatedPrincipal> running) {
        try {
            return running.join();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (ex.getCause() instanceof Error error) {
                throw error;
            }
            throw ex;
        }
    }

    /**
     * 主动驱逐单个 opaque token 的缓存条目。
     *
     * @param token 原始 opaque token
     */
    public void evict(String token) {
        cache.evict(token);
    }

    /**
     * 清空全部本地 introspection 缓存。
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

    static Instant expiresAt(OAuth2AuthenticatedPrincipal principal) {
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
