package com.chaos.security.api.token;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * opaque token introspection 成功结果的短期缓存。
 *
 * <p>资源服务器（Servlet）与网关（WebFlux）的 introspector 此前各自实现了一份完全相同的缓存逻辑。
 * 缓存策略与协议栈、Spring Security 类型无关，因此抽到这里，两侧只保留调用适配。策略：</p>
 * <ul>
 *     <li>只缓存成功结果，失败（token 无效、授权服务器异常）不缓存；</li>
 *     <li>key 为 token 的 SHA-256 摘要，内存中不保留 token 明文；</li>
 *     <li>过期时间取 {@code ttl} 与 token 自身过期时间的较小值；</li>
 *     <li>写满且全部未过期时放弃写入而不是淘汰或拒绝：缓存只是性能优化，不能影响鉴权正确性；</li>
 *     <li>授权服务器明确判定无效（inactive）的 token 进入短期负缓存（默认 10 秒，与成功缓存开关无关）：
 *     无效 token 不会再变为有效，负缓存不影响撤销实时性，却能挡住用同一个伪造 token 反复刷 introspection 端点。</li>
 * </ul>
 *
 * <p>一致性说明：token 被撤销后，最多在 {@code ttl} 时间内仍可能命中缓存，对撤销实时性要求高时应把 ttl 设为 0。</p>
 *
 * @param <P> 认证主体类型
 * @author Michael
 * @since 1.0.0
 */
public final class TokenIntrospectionCache<P> {

    private final Duration ttl;

    private final int maxSize;

    private final Clock clock;

    private final ChaosMetrics metrics;

    /**
     * 默认负缓存时长。
     */
    public static final Duration DEFAULT_NEGATIVE_TTL = Duration.ofSeconds(10);

    private final Map<String, Entry<P>> entries = new ConcurrentHashMap<>();

    private final Map<String, Instant> invalidEntries = new ConcurrentHashMap<>();

    private final Duration negativeTtl;

    private final AtomicBoolean pruning = new AtomicBoolean();

    /**
     * 创建缓存。
     *
     * @param ttl 缓存时长，null、0 或负数表示关闭缓存
     * @param maxSize 最大条目数
     * @param clock 时钟
     */
    public TokenIntrospectionCache(Duration ttl, int maxSize, Clock clock) {
        this(ttl, maxSize, clock, null);
    }

    /**
     * 创建带指标上报的缓存。
     *
     * @param ttl 缓存时长，null、0 或负数表示关闭缓存
     * @param maxSize 最大条目数
     * @param clock 时钟
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public TokenIntrospectionCache(Duration ttl, int maxSize, Clock clock, ChaosMetrics metrics) {
        this(ttl, maxSize, clock, metrics, DEFAULT_NEGATIVE_TTL);
    }

    /**
     * 创建带指标上报与自定义负缓存时长的缓存。
     *
     * @param ttl 成功结果缓存时长，null、0 或负数表示关闭成功缓存
     * @param maxSize 最大条目数（成功缓存与负缓存各自独立计数）
     * @param clock 时钟
     * @param metrics 治理指标端口，可为 {@code null}
     * @param negativeTtl 无效 token 负缓存时长，null、0 或负数表示关闭负缓存
     */
    public TokenIntrospectionCache(Duration ttl, int maxSize, Clock clock, ChaosMetrics metrics, Duration negativeTtl) {
        this.negativeTtl = negativeTtl == null || negativeTtl.isNegative() ? Duration.ZERO : negativeTtl;
        this.ttl = ttl == null ? Duration.ZERO : ttl;
        this.maxSize = Math.max(maxSize, 1);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * 是否启用缓存。
     */
    public boolean enabled() {
        return !ttl.isZero() && !ttl.isNegative();
    }

    /**
     * 读取未过期的缓存主体；过期条目会被顺带清除，并记录命中/未命中治理指标。
     *
     * @param token 原始 token
     * @return 命中返回主体
     */
    public Optional<P> get(String token) {
        if (!enabled()) {
            return Optional.empty();
        }
        String key = digest(token);
        Entry<P> entry = entries.get(key);
        if (entry == null) {
            metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "miss");
            return Optional.empty();
        }
        if (entry.expiresAt().isAfter(clock.instant())) {
            metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "hit");
            return Optional.of(entry.principal());
        }
        entries.remove(key, entry);
        metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "miss");
        return Optional.empty();
    }

    /**
     * 一次查询的结果：token 摘要（只算一次，后续写入与并发合并复用）、命中的主体或负缓存命中标记。
     *
     * @param key token 的 SHA-256 摘要（十六进制），可用作并发合并的 key，内存中不保留明文
     * @param principal 成功缓存命中的主体，未命中为 {@code null}
     * @param knownInvalid 负缓存命中（近期已被授权服务器判定为无效）
     * @param <P> 主体类型
     */
    public record Lookup<P>(String key, P principal, boolean knownInvalid) {

        /**
         * 是否命中成功缓存。
         *
         * @return 命中返回 {@code true}
         */
        public boolean hit() {
            return principal != null;
        }
    }

    /**
     * 查询成功缓存与负缓存，只计算一次摘要。
     *
     * <p>只记录 {@code hit} 与 {@code negative-hit} 指标；{@code miss} 由调用方在真正发起远程调用时通过
     * {@link #recordMiss()} 记录（并发合并的等待者与负缓存命中都不算未命中）。</p>
     *
     * @param token 原始 token
     * @return 查询结果
     */
    public Lookup<P> lookup(String token) {
        String key = digest(Objects.requireNonNull(token, "token must not be null"));
        Instant now = clock.instant();
        if (enabled()) {
            Entry<P> entry = entries.get(key);
            if (entry != null) {
                if (entry.expiresAt().isAfter(now)) {
                    metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "hit");
                    return new Lookup<>(key, entry.principal(), false);
                }
                entries.remove(key, entry);
            }
        }
        if (isKnownInvalidKey(key, now)) {
            metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "negative-hit");
            return new Lookup<>(key, null, true);
        }
        return new Lookup<>(key, null, false);
    }

    /**
     * 记录一次真正发起远程 introspection 的未命中（成功缓存关闭时不记录）。
     */
    public void recordMiss() {
        if (enabled()) {
            metrics.increment(ChaosMeterNames.SECURITY_INTROSPECTION_CACHE, ChaosMeterNames.TAG_OUTCOME, "miss");
        }
    }

    /**
     * 按 {@link #lookup} 得到的摘要写入成功结果。
     *
     * @param lookup 查询结果
     * @param principal 认证主体
     * @param tokenExpiresAt token 自身过期时间，可为空
     */
    public void put(Lookup<P> lookup, P principal, Instant tokenExpiresAt) {
        putKey(Objects.requireNonNull(lookup, "lookup must not be null").key(), principal, tokenExpiresAt);
    }

    /**
     * 记录授权服务器明确判定为无效的 token；基础设施故障（超时、5xx）不应调用本方法。
     *
     * @param lookup 查询结果
     */
    public void markInvalid(Lookup<P> lookup) {
        if (negativeTtl.isZero() || lookup == null) {
            return;
        }
        Instant now = clock.instant();
        if (invalidEntries.size() >= maxSize) {
            invalidEntries.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
            if (invalidEntries.size() >= maxSize) {
                return;
            }
        }
        invalidEntries.put(lookup.key(), now.plus(negativeTtl));
    }

    private boolean isKnownInvalidKey(String key, Instant now) {
        if (negativeTtl.isZero()) {
            return false;
        }
        Instant expiresAt = invalidEntries.get(key);
        if (expiresAt == null) {
            return false;
        }
        if (expiresAt.isAfter(now)) {
            return true;
        }
        invalidEntries.remove(key, expiresAt);
        return false;
    }

    /**
     * 主动剔除指定令牌缓存。
     *
     * @param token 原始 token
     */
    public void evict(String token) {
        if (token != null && !token.isBlank()) {
            entries.remove(digest(token));
        }
    }

    /**
     * 清空全部缓存条目。
     */
    public void clear() {
        entries.clear();
        invalidEntries.clear();
    }

    /**
     * 写入成功的 introspection 结果。
     *
     * @param token 原始 token
     * @param principal 认证主体
     * @param tokenExpiresAt token 自身过期时间，可为空
     */
    public void put(String token, P principal, Instant tokenExpiresAt) {
        if (!enabled() || principal == null) {
            return;
        }
        putKey(digest(token), principal, tokenExpiresAt);
    }

    private void putKey(String key, P principal, Instant tokenExpiresAt) {
        if (!enabled() || principal == null) {
            return;
        }
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        if (tokenExpiresAt != null && tokenExpiresAt.isBefore(expiresAt)) {
            expiresAt = tokenExpiresAt;
        }
        if (!expiresAt.isAfter(now)) {
            return;
        }
        if (entries.size() >= maxSize) {
            if (pruning.compareAndSet(false, true)) {
                try {
                    entries.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
                } finally {
                    pruning.set(false);
                }
            }
            if (entries.size() >= maxSize) {
                return;
            }
        }
        entries.put(key, new Entry<>(principal, expiresAt));
    }

    /**
     * 当前条目数，仅用于测试和监控。
     */
    public int size() {
        return entries.size();
    }

    /**
     * 每线程复用一个 {@link MessageDigest}。
     *
     * <p>{@code MessageDigest.getInstance} 每次都要走 JCA provider 查找，而 {@link #get} 位于网关和资源服务器的
     * 每请求路径上——开启缓存后每个请求至少一次、未命中两次。{@code MessageDigest} 非线程安全，
     * 但 {@code digest()} 调用后会自动 reset，同一线程内可以安全复用。</p>
     */
    private static final ThreadLocal<MessageDigest> SHA_256 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    });

    private static String digest(String token) {
        MessageDigest messageDigest = SHA_256.get();
        messageDigest.reset();
        return HexFormat.of().formatHex(messageDigest.digest(token.getBytes(StandardCharsets.UTF_8)));
    }

    private record Entry<P>(P principal, Instant expiresAt) {
    }
}
