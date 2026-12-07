package com.chaos.redis.key;

import com.chaos.core.context.RequestContext;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 租户感知缓存 key 生成策略。
 *
 * <p>当当前线程存在有效租户标识且缓存命名空间不在全局共享白名单 {@code globalNamespaces} 中时，
 * 自动构建 {@code <appPrefix>:t:<tenantId>:<namespace>:<key>}；无租户上下文或命中全局共享白名单时，
 * 构建 {@code <appPrefix>:global:<namespace>:<key>}，从根源阻断多租户共享 Redis 时的跨租户串数据风险。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TenantAwareCacheKeyStrategy implements CacheKeyStrategy {

    private final CacheKeyStrategy delegate;

    private final RedisKeyPrefix prefix;

    private final Set<String> globalNamespaces;

    private final Supplier<String> tenantIdSupplier;

    /**
     * 使用空前缀、无全局白名单与 {@link RequestContext#tenantId()} 创建策略。
     */
    public TenantAwareCacheKeyStrategy() {
        this(RedisKeyPrefix.none(), Set.of());
    }

    /**
     * 使用指定应用前缀与全局共享缓存命名空间白名单创建策略。
     *
     * @param prefix 应用级 Redis key 前缀
     * @param globalNamespaces 跨租户共享的全局缓存命名空间白名单
     */
    public TenantAwareCacheKeyStrategy(RedisKeyPrefix prefix, Collection<String> globalNamespaces) {
        this(new DefaultCacheKeyStrategy(), prefix, globalNamespaces, RequestContext::tenantId);
    }

    /**
     * 使用完整自定义委托、前缀、全局白名单与租户读取器创建策略。
     *
     * @param delegate 基础命名空间拼接策略
     * @param prefix 应用级 Redis key 前缀
     * @param globalNamespaces 跨租户共享的全局缓存命名空间白名单
     * @param tenantIdSupplier 当前租户标识提供函数
     */
    public TenantAwareCacheKeyStrategy(
            CacheKeyStrategy delegate,
            RedisKeyPrefix prefix,
            Collection<String> globalNamespaces,
            Supplier<String> tenantIdSupplier) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.prefix = prefix == null ? RedisKeyPrefix.none() : prefix;
        this.globalNamespaces = normalizeNamespaces(globalNamespaces);
        this.tenantIdSupplier = Objects.requireNonNull(tenantIdSupplier, "tenantIdSupplier must not be null");
    }

    /**
     * 判断指定命名空间是否属于跨租户全局共享白名单。
     *
     * @param namespace 缓存命名空间
     * @return 命中全局共享白名单时返回 {@code true}
     */
    public boolean isGlobalNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return false;
        }
        return globalNamespaces.contains(namespace.trim());
    }

    @Override
    public String build(String namespace, String key) {
        String normalizedNamespace = namespace == null ? "" : namespace.trim();
        String baseKey = delegate.build(normalizedNamespace, key);
        String rawTenantId = tenantIdSupplier.get();
        String tenantId = rawTenantId == null ? "" : rawTenantId.trim();
        String scopedKey;
        if (!tenantId.isEmpty() && !isGlobalNamespace(normalizedNamespace)) {
            scopedKey = "t:" + tenantId + ":" + baseKey;
        } else {
            scopedKey = "global:" + baseKey;
        }
        return prefix.apply(scopedKey);
    }

    private static Set<String> normalizeNamespaces(Collection<String> namespaces) {
        if (namespaces == null || namespaces.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String ns : namespaces) {
            if (ns != null && !ns.isBlank()) {
                normalized.add(ns.trim());
            }
        }
        return normalized.isEmpty() ? Set.of() : Set.copyOf(normalized);
    }
}
