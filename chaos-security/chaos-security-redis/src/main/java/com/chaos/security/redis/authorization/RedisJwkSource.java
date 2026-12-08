package com.chaos.security.redis.authorization;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 基于 Redis 的多实例共享与动态轮换 {@link JWKSource} 实现。
 *
 * <p>解决多副本授权服务器部署时未挂载静态 PEM 密钥或需要在线动态轮换签名密钥的场景：</p>
 * <ul>
 *     <li>首次启动时通过 {@code SETNX} 原子协商初始签名密钥集（{@code JWKSet.toString(false)} 保留当前签名私钥），
 *     确保所有副本收敛到同一把签名私钥而互不覆盖；</li>
 *     <li>读取侧内置短期本地缓存（{@code cacheTtl}），避免每次签发与 {@code /oauth2/jwks} 请求都穿透 Redis；</li>
 *     <li>支持调用 {@link #rotate(RSAKey)} 在线切换新签名密钥，旧私钥自动退化为仅验签的公钥保留在集合中。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisJwkSource implements JWKSource<SecurityContext> {

    private static final int DEFAULT_MAX_RETAINED_KEYS = 8;

    private static final int MAX_CAS_RETRIES = 5;

    private static final DefaultRedisScript<Long> CAS_SET_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then redis.call('SET', KEYS[1], ARGV[2]) return 1 else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    private final String redisKey;

    private final Supplier<JWKSet> initialJwkSetSupplier;

    private final List<JWK> additionalPublicKeys;

    private final Duration cacheTtl;

    private final Clock clock;

    private final int maxRetainedKeys;

    private final ReentrantLock lock = new ReentrantLock();

    private volatile CachedJwkSet cached;

    /**
     * 创建 Redis 共享 JWK 源。
     *
     * @param redisTemplate Redis 字符串模板
     * @param redisKey 存储 JWKSet JSON 的 Redis key
     * @param initialJwkSetSupplier Redis 为空时的初始 JWKSet 生成器
     * @param additionalPublicKeys 额外附加的轮换期历史公钥列表
     * @param cacheTtl 本地缓存刷新时长
     */
    public RedisJwkSource(
            StringRedisTemplate redisTemplate,
            String redisKey,
            Supplier<JWKSet> initialJwkSetSupplier,
            List<JWK> additionalPublicKeys,
            Duration cacheTtl) {
        this(redisTemplate, redisKey, initialJwkSetSupplier, additionalPublicKeys, cacheTtl, Clock.systemUTC());
    }

    /**
     * 创建支持时钟注入的 Redis 共享 JWK 源。
     */
    public RedisJwkSource(
            StringRedisTemplate redisTemplate,
            String redisKey,
            Supplier<JWKSet> initialJwkSetSupplier,
            List<JWK> additionalPublicKeys,
            Duration cacheTtl,
            Clock clock) {
        this(redisTemplate, redisKey, initialJwkSetSupplier, additionalPublicKeys, cacheTtl, clock, DEFAULT_MAX_RETAINED_KEYS);
    }

    /**
     * 创建支持时钟注入与历史验签公钥上限控制的 Redis 共享 JWK 源。
     */
    public RedisJwkSource(
            StringRedisTemplate redisTemplate,
            String redisKey,
            Supplier<JWKSet> initialJwkSetSupplier,
            List<JWK> additionalPublicKeys,
            Duration cacheTtl,
            Clock clock,
            int maxRetainedKeys) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.redisKey = (redisKey == null || redisKey.isBlank()) ? "chaos:authorization:jwk:set" : redisKey.trim();
        this.initialJwkSetSupplier = Objects.requireNonNull(initialJwkSetSupplier, "initialJwkSetSupplier must not be null");
        this.additionalPublicKeys = additionalPublicKeys == null ? List.of() : List.copyOf(additionalPublicKeys);
        this.cacheTtl = cacheTtl == null ? Duration.ZERO : cacheTtl;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.maxRetainedKeys = Math.max(1, maxRetainedKeys);
    }

    @Override
    public List<JWK> get(JWKSelector jwkSelector, SecurityContext context) throws KeySourceException {
        JWKSet jwkSet = currentJwkSet();
        return jwkSelector.select(jwkSet);
    }

    /**
     * 在线轮换为新的 RSA 签名密钥：原有私钥自动降级为仅含公钥的验签密钥保留在集合中，
     * 并使用 Redis CAS 避免多实例并发轮换互相覆盖，同时裁剪超出上限的历史公钥。
     *
     * @param newSigningKey 新的包含私钥的 RSA JWK
     */
    public void rotate(RSAKey newSigningKey) {
        Objects.requireNonNull(newSigningKey, "newSigningKey must not be null");
        if (!newSigningKey.isPrivate()) {
            throw new IllegalArgumentException("newSigningKey must include private key material");
        }
        lock.lock();
        try {
            for (int attempt = 0; attempt < MAX_CAS_RETRIES; attempt++) {
                String previousJson = redisTemplate.opsForValue().get(redisKey);
                JWKSet existing;
                if (previousJson != null && !previousJson.isBlank()) {
                    existing = parseJwkSet(previousJson);
                } else {
                    existing = loadOrInitializeFromRedis();
                    previousJson = redisTemplate.opsForValue().get(redisKey);
                }
                List<JWK> updated = new ArrayList<>();
                updated.add(newSigningKey);
                Set<String> seenKids = new LinkedHashSet<>();
                if (newSigningKey.getKeyID() != null) {
                    seenKids.add(newSigningKey.getKeyID());
                }
                for (JWK key : existing.getKeys()) {
                    if (updated.size() >= maxRetainedKeys) {
                        break;
                    }
                    JWK publicOnly = key.toPublicJWK();
                    if (publicOnly != null && (publicOnly.getKeyID() == null || seenKids.add(publicOnly.getKeyID()))) {
                        updated.add(publicOnly);
                    }
                }
                JWKSet rotatedSet = mergeAdditionalPublicKeys(new JWKSet(updated));
                String updatedJson = rotatedSet.toString(false);
                if (previousJson != null && !previousJson.isBlank()) {
                    Long casResult = redisTemplate.execute(CAS_SET_SCRIPT, List.of(redisKey), previousJson, updatedJson);
                    if (casResult == null) {
                        redisTemplate.opsForValue().set(redisKey, updatedJson);
                        updateCache(rotatedSet);
                        return;
                    }
                    if (casResult == 1L) {
                        updateCache(rotatedSet);
                        return;
                    }
                    continue;
                }
                redisTemplate.opsForValue().set(redisKey, updatedJson);
                updateCache(rotatedSet);
                return;
            }
            throw new IllegalStateException("Concurrent JWK rotation conflict exceeded retries for key: " + redisKey);
        } catch (KeySourceException ex) {
            throw new IllegalStateException("Failed to load existing JWK set before rotation", ex);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 强制清空本地缓存，使下一次调用立即从 Redis 重新拉取。
     */
    public void invalidateCache() {
        this.cached = null;
    }

    private JWKSet currentJwkSet() throws KeySourceException {
        Instant now = clock.instant();
        CachedJwkSet snapshot = this.cached;
        if (snapshot != null && snapshot.expiresAt().isAfter(now)) {
            return snapshot.jwkSet();
        }
        lock.lock();
        try {
            snapshot = this.cached;
            if (snapshot != null && snapshot.expiresAt().isAfter(clock.instant())) {
                return snapshot.jwkSet();
            }
            JWKSet loaded = mergeAdditionalPublicKeys(loadOrInitializeFromRedis());
            updateCache(loaded);
            return loaded;
        } finally {
            lock.unlock();
        }
    }

    private JWKSet loadOrInitializeFromRedis() throws KeySourceException {
        String json = redisTemplate.opsForValue().get(redisKey);
        if (json != null && !json.isBlank()) {
            return parseJwkSet(json);
        }
        JWKSet candidate = Objects.requireNonNull(initialJwkSetSupplier.get(), "initial JWKSet must not be null");
        Boolean initialized = redisTemplate.opsForValue().setIfAbsent(redisKey, candidate.toString(false));
        if (Boolean.TRUE.equals(initialized)) {
            return candidate;
        }
        String existing = redisTemplate.opsForValue().get(redisKey);
        if (existing != null && !existing.isBlank()) {
            return parseJwkSet(existing);
        }
        throw new KeySourceException("Failed to initialize or reload shared JWKSet from Redis key: " + redisKey);
    }

    private JWKSet mergeAdditionalPublicKeys(JWKSet base) {
        if (additionalPublicKeys.isEmpty()) {
            return base;
        }
        List<JWK> merged = new ArrayList<>(base.getKeys());
        Set<String> existingKids = new LinkedHashSet<>();
        for (JWK key : merged) {
            if (key.getKeyID() != null) {
                existingKids.add(key.getKeyID());
            }
        }
        for (JWK extra : additionalPublicKeys) {
            JWK publicOnly = extra.toPublicJWK();
            if (publicOnly != null && (publicOnly.getKeyID() == null || existingKids.add(publicOnly.getKeyID()))) {
                merged.add(publicOnly);
            }
        }
        return new JWKSet(merged);
    }

    private void updateCache(JWKSet jwkSet) {
        if (!cacheTtl.isZero() && !cacheTtl.isNegative()) {
            this.cached = new CachedJwkSet(jwkSet, clock.instant().plus(cacheTtl));
        } else {
            this.cached = null;
        }
    }

    private static JWKSet parseJwkSet(String json) throws KeySourceException {
        try {
            return JWKSet.parse(json);
        } catch (ParseException ex) {
            throw new KeySourceException("Failed to parse JWKSet from Redis", ex);
        }
    }

    private record CachedJwkSet(JWKSet jwkSet, Instant expiresAt) {
    }
}
