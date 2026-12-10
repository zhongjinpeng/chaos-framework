package com.chaos.service.number;

import com.chaos.core.number.SequenceStore;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 基于数据库号段的计数器：每次从表中取一段（{@code step} 个号）缓存在内存，用完再取，表结构见
 * {@code db/chaos-sequence-schema-{h2,mysql,postgresql}.sql}。
 *
 * <p>号段在独立事务（{@code REQUIRES_NEW}）中分配：业务事务回滚不会让号段被重复分配。
 * 进程重启后未用完的号段丢弃，单号会跳号但不会重复；{@code step = 1} 时连续，但每个号访问一次数据库。
 * 本地号段缓存按 {@link SequenceStore#next(String, Duration)} 传入的 TTL 淘汰：周期结束后不再使用的 key（按日、按月重置的规则
 * 每个周期都会产生新 key）不会无限占用堆内存；永不重置（TTL 为 {@code null}）的 key 一直保留。
 * 过期历史周期记录可通过 {@link #purgeExpiredPeriods(LocalDate, int)} 或 {@link #deleteKeysBeforePeriod(String, String, int)} 定期清理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcSequenceStore implements SequenceStore {

    private static final Pattern SAFE_TABLE_NAME =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private static final DateTimeFormatter YEAR_MONTH_FORMAT = DateTimeFormatter.ofPattern("yyyyMM");

    private final JdbcOperations jdbcOperations;

    private final TransactionTemplate transactionTemplate;

    private final String tableName;

    private final int step;

    private final Map<String, Segment> segments = new ConcurrentHashMap<>();

    private static final long SWEEP_INTERVAL_NANOS = Duration.ofMinutes(1).toNanos();

    private final AtomicLong lastSweep = new AtomicLong(System.nanoTime());

    /**
     * 创建号段计数器。
     *
     * @param jdbcOperations JDBC 操作
     * @param transactionTemplate 事务模板，会被设置为 REQUIRES_NEW
     * @param tableName 表名（支持 {@code schema.table}）
     * @param step 每次分配的号段大小
     */
    public JdbcSequenceStore(JdbcOperations jdbcOperations, TransactionTemplate transactionTemplate, String tableName,
            int step) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.transactionTemplate = new TransactionTemplate(Objects.requireNonNull(
                transactionTemplate.getTransactionManager(), "transactionManager must not be null"));
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        if (tableName == null || !SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid sequence table name: " + tableName);
        }
        this.tableName = tableName;
        this.step = Math.max(step, 1);
    }

    @Override
    public long next(String key, Duration ttl) {
        Segment segment = segments.computeIfAbsent(key, ignored -> new Segment());
        segment.lock.lock();
        try {
            if (segment.next > segment.max) {
                long max = allocate(key);
                segment.next = max - step + 1;
                segment.max = max;
            }
            segment.expiresAt = ttl == null || ttl.isNegative() || ttl.isZero()
                    ? Long.MAX_VALUE
                    : System.nanoTime() + ttl.toNanos();
            return segment.next++;
        } finally {
            segment.lock.unlock();
            sweepExpiredSegments();
        }
    }

    /**
     * 每分钟最多一次，移除 TTL 内未再使用的号段。被移除后同一 key 再次使用只会重新取一段（跳号），不会重号。
     */
    private void sweepExpiredSegments() {
        long now = System.nanoTime();
        long last = lastSweep.get();
        if (now - last < SWEEP_INTERVAL_NANOS || !lastSweep.compareAndSet(last, now)) {
            return;
        }
        segments.entrySet().removeIf(entry -> {
            Segment segment = entry.getValue();
            return segment.expiresAt != Long.MAX_VALUE && now - segment.expiresAt > 0 && !segment.lock.isLocked();
        });
    }

    /**
     * 本地缓存的号段数量。
     */
    int cachedSegmentCount() {
        return segments.size();
    }

    /**
     * 清理早于截止日期的历史周期记录（同时移除本地内存中的过期号段缓存），保留 {@code all}（永不重置）记录。
     *
     * <p>自动识别 {@code bizno:<rule>[:<tenant>]:<period>} 末尾周期格式：
     * {@code yyyyMMdd}（按日）、{@code yyyyMM}（按月）、{@code yyyy}（按年）。</p>
     *
     * @param cutoffDate 截止日期（早于该日期对应周期的记录将被清理）
     * @param limit 单批最大删除条数
     * @return 实际删除的数据库行数
     */
    public int purgeExpiredPeriods(LocalDate cutoffDate, int limit) {
        return purgeExpiredPeriods("bizno:", cutoffDate, limit);
    }

    /**
     * 按 key 前缀清理早于截止日期的历史周期记录（同时驱逐内存号段缓存）。
     *
     * @param keyPrefix key 前缀（例如 {@code "bizno:"}）
     * @param cutoffDate 截止日期
     * @param limit 单批最大删除条数
     * @return 实际删除的数据库行数
     */
    public int purgeExpiredPeriods(String keyPrefix, LocalDate cutoffDate, int limit) {
        Objects.requireNonNull(cutoffDate, "cutoffDate must not be null");
        if (limit <= 0) {
            return 0;
        }
        String normalizedPrefix = keyPrefix == null ? "" : keyPrefix;
        String dailyCutoff = DateTimeFormatter.BASIC_ISO_DATE.format(cutoffDate);
        String monthlyCutoff = YEAR_MONTH_FORMAT.format(cutoffDate);
        String yearlyCutoff = String.format("%04d", cutoffDate.getYear());

        String likePattern = escapeLikePrefix(normalizedPrefix) + "%";
        int pageSize = Math.min(Math.max(limit * 2, 200), 2000);
        int deleted = 0;
        String cursor = "";
        while (deleted < limit) {
            List<String> keys = jdbcOperations.queryForList(
                    "select seq_key from " + tableName
                            + " where seq_key > ? and seq_key like ? escape '!' order by seq_key asc limit ?",
                    String.class,
                    cursor,
                    likePattern,
                    pageSize);
            if (keys.isEmpty()) {
                break;
            }
            for (String key : keys) {
                cursor = key;
                if (deleted >= limit) {
                    break;
                }
                if (isExpiredKey(key, dailyCutoff, monthlyCutoff, yearlyCutoff)) {
                    deleted += jdbcOperations.update("delete from " + tableName + " where seq_key = ?", key);
                    segments.remove(key);
                }
            }
            if (keys.size() < pageSize) {
                break;
            }
        }
        return deleted;
    }

    /**
     * 清理指定单号规则在给定周期之前（不含该周期）的历史记录（支持含租户与不含租户的 key）。
     *
     * @param ruleCode 单号规则编码（如 {@code order}）
     * @param periodExclusive 保留的最小周期字符串（如 {@code 20261206} 或 {@code 202612}）
     * @param limit 单批最大删除条数
     * @return 实际删除的数据库行数
     */
    public int deleteKeysBeforePeriod(String ruleCode, String periodExclusive, int limit) {
        if (ruleCode == null || ruleCode.isBlank()) {
            throw new IllegalArgumentException("ruleCode must not be blank");
        }
        if (periodExclusive == null || periodExclusive.isBlank() || !isAllDigits(periodExclusive)) {
            throw new IllegalArgumentException("periodExclusive must be numeric period string: " + periodExclusive);
        }
        if (limit <= 0) {
            return 0;
        }
        String rulePrefix = "bizno:" + ruleCode.trim() + ":";
        String likePattern = escapeLikePrefix(rulePrefix) + "%";
        int pageSize = Math.min(Math.max(limit * 2, 200), 2000);
        int deleted = 0;
        String cursor = "";
        while (deleted < limit) {
            List<String> keys = jdbcOperations.queryForList(
                    "select seq_key from " + tableName
                            + " where seq_key > ? and seq_key like ? escape '!' order by seq_key asc limit ?",
                    String.class,
                    cursor,
                    likePattern,
                    pageSize);
            if (keys.isEmpty()) {
                break;
            }
            for (String key : keys) {
                cursor = key;
                if (deleted >= limit) {
                    break;
                }
                String period = extractPeriodSuffix(key);
                if (period != null
                        && period.length() == periodExclusive.length()
                        && isAllDigits(period)
                        && period.compareTo(periodExclusive) < 0) {
                    deleted += jdbcOperations.update("delete from " + tableName + " where seq_key = ?", key);
                    segments.remove(key);
                }
            }
            if (keys.size() < pageSize) {
                break;
            }
        }
        return deleted;
    }

    private static boolean isExpiredKey(String key, String dailyCutoff, String monthlyCutoff, String yearlyCutoff) {
        String period = extractPeriodSuffix(key);
        if (period == null || "all".equals(period) || !isAllDigits(period)) {
            return false;
        }
        return switch (period.length()) {
            case 8 -> period.compareTo(dailyCutoff) < 0;
            case 6 -> period.compareTo(monthlyCutoff) < 0;
            case 4 -> period.compareTo(yearlyCutoff) < 0;
            default -> false;
        };
    }

    private static String extractPeriodSuffix(String key) {
        if (key == null) {
            return null;
        }
        int lastColon = key.lastIndexOf(':');
        if (lastColon < 0 || lastColon == key.length() - 1) {
            return null;
        }
        return key.substring(lastColon + 1);
    }

    private static boolean isAllDigits(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch < '0' || ch > '9') {
                return false;
            }
        }
        return !text.isEmpty();
    }

    private static String escapeLikePrefix(String prefix) {
        return prefix.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /**
     * 分配一个号段，返回号段上限。
     */
    private long allocate(String key) {
        RuntimeException failure = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Long max = transactionTemplate.execute(status -> {
                    if (jdbcOperations.update("update " + tableName
                            + " set current_value = current_value + ? where seq_key = ?", step, key) == 0) {
                        jdbcOperations.update("insert into " + tableName + " (seq_key, current_value) values (?, ?)",
                                key, step);
                        return (long) step;
                    }
                    return jdbcOperations.queryForObject("select current_value from " + tableName + " where seq_key = ?",
                            Long.class, key);
                });
                if (max != null) {
                    return max;
                }
            } catch (DuplicateKeyException | PessimisticLockingFailureException ex) {
                // 并发首次分配：另一实例刚插入同一 key，或双方都持有 MySQL 间隙锁、本事务被选为死锁牺牲者。
                // 重新开一个事务改走递增（PostgreSQL 中出错的事务不能继续使用）。
                failure = ex;
            }
        }
        throw new IllegalStateException("Failed to allocate sequence segment for " + key, failure);
    }

    /**
     * 内存中的当前号段。
     */
    private static final class Segment {

        private final ReentrantLock lock = new ReentrantLock();

        private long next = 1;

        private long max;

        private volatile long expiresAt = Long.MAX_VALUE;
    }
}
