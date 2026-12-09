package com.chaos.security.redis.access;

import com.chaos.security.api.access.AccessPolicyFactory;
import com.chaos.security.api.access.AuthorizationPolicy;
import com.chaos.security.api.access.AuthorizationPolicyJsonCodec;
import com.chaos.security.api.access.AuthorizationPolicySource;
import com.chaos.security.api.access.PolicyDefinition;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 从 Redis 读取 ABAC 策略。
 *
 * <p>策略以 JSON 数组存在一个 key 里（默认 {@code chaos:security:access:policies}），字段与
 * {@code chaos.security.access.policies} 配置完全一致，因此可以先在配置里调通再搬到 Redis。
 * 改完策略不需要重启：由 {@code CachingAuthorizationPolicySource} 按 TTL 重新拉取。</p>
 *
 * <p>key 使用明文 {@link StringRedisTemplate}，可以直接用 redis-cli 查看和修改，也便于运维脚本灰度发布策略。</p>
 *
 * <p>key 缺失不等于“没有策略”：策略里往往是 DENY 规则，key 被淘汰（maxmemory 策略）、误删或 FLUSHDB 后
 * 如果按空列表处理，等于静默放行所有被拒绝的请求。因此：</p>
 * <ul>
 *     <li>本实例从未读到过该 key（新部署尚未发布策略）：按空策略处理；</li>
 *     <li>曾经读到过、之后 key 消失或变成空白值：继续使用最后一次成功加载的策略（last-known-good），
 *     记录 ERROR 日志并累加 {@link #missingKeyCount()}，直到 key 重新出现；</li>
 *     <li>要清空策略必须显式写入 {@code []}；</li>
 *     <li>key 中的 JSON 非法或策略校验失败（例如升级后更严格的校验拒绝了历史策略）：继续使用 last-known-good，
 *     本实例从未加载过时尝试本地快照，记录 ERROR 日志（含失败原因与策略 ID）并累加 {@link #invalidPolicyCount()}；
 *     两者都没有时抛出异常，由调用方按 fail-closed 处理；</li>
 *     <li>Redis 访问失败直接抛出异常，由调用方按 fail-closed 处理（拒绝请求），不会放行。</li>
 * </ul>
 * <p>last-known-good 默认只保存在进程内存中，实例重启后 key 仍缺失时只能按空策略处理。配置了本地快照文件
 * （{@code chaos.security.access.policy-snapshot-path} / {@code chaos.gateway.access.policy-snapshot-path}）后，
 * 每次从存在的 key 成功加载且内容变化时，都会把原始 JSON 原子地（临时文件 + rename）写入该文件；
 * 实例启动后若从未读到过 key 而 key 缺失，则从快照文件恢复 last-known-good（同样记录 ERROR 日志）。
 * 快照写入失败只记录告警，不影响鉴权；快照文件存在但无法读取或解析时抛出异常，按 fail-closed 处理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisAuthorizationPolicySource implements AuthorizationPolicySource {

    /**
     * 默认策略 key。
     */
    public static final String DEFAULT_KEY = "chaos:security:access:policies";

    private final StringRedisTemplate redisTemplate;

    private final String key;

    private static final Logger log = LoggerFactory.getLogger(RedisAuthorizationPolicySource.class);

    private final AuthorizationPolicyJsonCodec codec;

    private final AtomicLong missingKeyCount = new AtomicLong();

    private final AtomicLong invalidPolicyCount = new AtomicLong();

    /**
     * 最后一次从存在的 key 成功加载的策略；从未加载过时为 {@code null}。
     */
    private volatile List<AuthorizationPolicy> lastKnownGood;

    private volatile boolean servingLastKnownGood;

    /**
     * 本地快照文件；为 {@code null} 时不做持久化兜底。
     */
    private final Path snapshotPath;

    /**
     * 最后一次写入快照文件的 JSON，内容未变化时跳过写盘。
     */
    private volatile String lastSnapshotJson;

    /**
     * 使用默认 key 创建策略来源。
     */
    public RedisAuthorizationPolicySource(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_KEY, new AuthorizationPolicyJsonCodec());
    }

    /**
     * 创建策略来源。
     *
     * @param redisTemplate 字符串序列化的 Redis 模板
     * @param key 策略 key，为空时使用 {@link #DEFAULT_KEY}
     * @param codec JSON 编解码器
     */
    public RedisAuthorizationPolicySource(
            StringRedisTemplate redisTemplate,
            String key,
            AuthorizationPolicyJsonCodec codec) {
        this(redisTemplate, key, codec, null);
    }

    /**
     * 创建带本地快照兜底的策略来源。
     *
     * @param redisTemplate 字符串序列化的 Redis 模板
     * @param key 策略 key，为空时使用 {@link #DEFAULT_KEY}
     * @param codec JSON 编解码器
     * @param snapshotPath 本地快照文件路径，为 {@code null} 时只在内存中保留 last-known-good
     */
    public RedisAuthorizationPolicySource(
            StringRedisTemplate redisTemplate,
            String key,
            AuthorizationPolicyJsonCodec codec,
            Path snapshotPath) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.key = key == null || key.isBlank() ? DEFAULT_KEY : key.trim();
        this.codec = codec == null ? new AuthorizationPolicyJsonCodec() : codec;
        this.snapshotPath = snapshotPath;
    }

    @Override
    public List<AuthorizationPolicy> policies() {
        String json = redisTemplate.opsForValue().get(key);
        if (json == null || json.isBlank()) {
            List<AuthorizationPolicy> previous = lastKnownGood;
            if (previous == null) {
                previous = restoreFromSnapshot("不存在");
            }
            if (previous == null) {
                return List.of();
            }
            servingLastKnownGood = true;
            long count = missingKeyCount.incrementAndGet();
            log.error("Redis 授权策略 key {} 已不存在或为空（累计 {} 次），继续使用最后一次加载的 {} 条策略；"
                            + "如需清空策略请显式写入 []",
                    key, count, previous.size());
            return previous;
        }
        List<AuthorizationPolicy> loaded;
        try {
            List<PolicyDefinition> definitions = codec.decode(json, "Redis key " + key);
            loaded = List.copyOf(AccessPolicyFactory.create(definitions, "Redis key " + key + " 中的策略"));
        } catch (RuntimeException ex) {
            return fallbackOnInvalidPolicies(ex);
        }
        lastKnownGood = loaded;
        servingLastKnownGood = false;
        writeSnapshot(json);
        return loaded;
    }

    /**
     * key 中的策略无法解析或校验失败时沿用 last-known-good 或本地快照；两者都没有时抛出原异常（fail-closed）。
     */
    private List<AuthorizationPolicy> fallbackOnInvalidPolicies(RuntimeException failure) {
        long count = invalidPolicyCount.incrementAndGet();
        List<AuthorizationPolicy> previous = lastKnownGood;
        if (previous == null) {
            try {
                previous = restoreFromSnapshot("中的策略无法解析或校验失败");
            } catch (RuntimeException snapshotFailure) {
                failure.addSuppressed(snapshotFailure);
            }
        }
        if (previous == null) {
            log.error("Redis 授权策略 key {} 中的策略无法解析或校验失败（累计 {} 次），且没有可用的 last-known-good "
                    + "或本地快照，按 fail-closed 拒绝请求：{}", key, count, failure.getMessage());
            throw failure;
        }
        servingLastKnownGood = true;
        log.error("Redis 授权策略 key {} 中的策略无法解析或校验失败（累计 {} 次），继续使用最后一次加载的 {} 条策略；"
                + "请修正后重新发布：{}", key, count, previous.size(), failure.getMessage());
        return previous;
    }

    private List<AuthorizationPolicy> restoreFromSnapshot(String reason) {
        if (snapshotPath == null || !Files.isRegularFile(snapshotPath)) {
            return null;
        }
        String json;
        try {
            json = Files.readString(snapshotPath, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("读取授权策略本地快照失败: " + snapshotPath, ex);
        }
        if (json.isBlank()) {
            return null;
        }
        String source = "本地快照 " + snapshotPath;
        List<AuthorizationPolicy> restored = List.copyOf(
                AccessPolicyFactory.create(codec.decode(json, source), source + " 中的策略"));
        lastKnownGood = restored;
        lastSnapshotJson = json;
        log.error("Redis 授权策略 key {} {}且本实例从未加载过，已从本地快照 {} 恢复 {} 条策略；"
                + "请尽快重新发布策略到 Redis", key, reason, snapshotPath, restored.size());
        return restored;
    }

    private void writeSnapshot(String json) {
        if (snapshotPath == null || json.equals(lastSnapshotJson)) {
            return;
        }
        try {
            Path absolute = snapshotPath.toAbsolutePath();
            Path directory = absolute.getParent();
            if (directory != null) {
                Files.createDirectories(directory);
            }
            Path temp = Files.createTempFile(directory, absolute.getFileName().toString(), ".tmp");
            try {
                Files.writeString(temp, json, StandardCharsets.UTF_8);
                try {
                    Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            lastSnapshotJson = json;
        } catch (IOException | RuntimeException ex) {
            log.warn("写入授权策略本地快照 {} 失败，重启且 Redis key 缺失时将无法恢复：{}", snapshotPath, ex.toString());
        }
    }

    /**
     * 本地快照文件路径，未配置时为 {@code null}。
     */
    public Path snapshotPath() {
        return snapshotPath;
    }

    /**
     * 最近一次读取是否因为 key 缺失或策略非法而沿用了最后一次加载的策略，可接入健康检查或告警。
     */
    public boolean isServingLastKnownGood() {
        return servingLastKnownGood;
    }

    /**
     * 曾加载过策略后读到 key 缺失（或空白值）的累计次数。
     */
    public long missingKeyCount() {
        return missingKeyCount.get();
    }

    /**
     * key 中的策略无法解析或校验失败的累计次数（无论是否有 last-known-good 兜底）。
     */
    public long invalidPolicyCount() {
        return invalidPolicyCount.get();
    }

    /**
     * 策略 key。
     */
    public String key() {
        return key;
    }

    /**
     * 把策略写入 Redis，供运维脚本和测试使用。
     */
    public void save(List<PolicyDefinition> definitions) {
        redisTemplate.opsForValue().set(key, codec.encode(definitions));
    }
}
