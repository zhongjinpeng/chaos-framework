package com.chaos.mq.jdbc;

import com.chaos.core.sql.SqlIdentifiers;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.RawJsonPayload;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.reliable.ReliableMessage;
import com.chaos.mq.reliable.ReliableMessageStatus;
import com.chaos.mq.reliable.UnreadablePayload;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.lang.reflect.Modifier;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 基于 JDBC 的 outbox 消息仓储。
 *
 * <p>该实现只负责可靠消息持久化，不直接依赖具体 MQ SDK。业务事务内保存 outbox 后，
 * 由 `ReliableMessageDispatcher` 异步读取并调用真实 `MessagePublisher`。</p>
 *
 * <p>多实例安全依赖两点：抢占使用带状态条件的 UPDATE（只有一个实例能更新成功）；回写结果使用
 * {@link #completeClaim}，要求 {@code claim_owner} 仍是当前实例。抢占方式见 {@link OutboxClaimStrategy}：
 * 支持的数据库上可在短事务内用 {@code FOR UPDATE SKIP LOCKED} 锁定候选行，条件 UPDATE 始终保留作为兜底。</p>
 *
 * <p>抢占时载荷类不可加载的消息以 {@link RawJsonPayload} 原样透传；载荷类可加载但 JSON 不兼容的消息仍会被抢占，
 * 载荷以 {@link UnreadablePayload} 代替，由派发器按发送失败退避重试，超过最大重试次数后进入死信。</p>
 *
 * <p>同键严格顺序（可选）：表中存在 {@code ordering_key} 列时，保存消息会写入
 * {@link MessageHeaders#ORDERING_KEY} 头的值；抢占时，只要同一顺序键下存在 id 更小、状态为
 * PENDING / RETRYING / SENDING 的消息，后面的消息就不会被抢占，即同键同时最多一条在途。
 * 进入 DEAD_LETTER 的消息不再阻塞同键后续消息（否则一条毒消息会永久卡住该键）；之后重放该死信会晚于后续消息投递。
 * 没有该列时行为与旧版本一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcOutboxMessageRepository implements OutboxMessageRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcOutboxMessageRepository.class);

    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };

    /**
     * 抢占候选窗口相对 limit 的倍数。
     */
    private static final int CLAIM_CANDIDATE_FACTOR = 3;

    /**
     * ordering_key 列长度，超长的顺序键会被截断（只会让更多消息串行，不会破坏顺序）。
     */
    static final int ORDERING_KEY_MAX_LENGTH = 255;

    /**
     * 配置了受信包后仍始终允许的 JDK 值类型包（集合、字符串、数字、时间）。
     */
    private static final List<String> ALWAYS_TRUSTED_PAYLOAD_PACKAGES =
            List.of("java.lang.", "java.util.", "java.time.", "java.math.");

    private final JdbcOperations jdbcOperations;

    private final ObjectMapper objectMapper;

    private final String tableName;

    private final String claimOwner;

    private final TransactionOperations claimTransactions;

    private final OutboxClaimStrategy claimStrategy;

    private final boolean strictOrdering;

    /**
     * 允许按类型头反序列化的载荷包前缀（均以 {@code .} 结尾）；为空表示不限制。
     */
    private volatile List<String> trustedPayloadPackages = List.of();

    private volatile Boolean skipLockedSupported;

    private volatile Boolean orderingColumnPresent;

    /**
     * 创建 JDBC outbox 仓储：使用条件 UPDATE 抢占，存在 {@code ordering_key} 列时启用同键严格顺序。
     *
     * @param jdbcOperations JDBC 操作入口
     * @param objectMapper JSON 序列化入口
     * @param tableName outbox 表名
     */
    public JdbcOutboxMessageRepository(JdbcOperations jdbcOperations, ObjectMapper objectMapper, String tableName) {
        this(jdbcOperations, objectMapper, tableName, null, OutboxClaimStrategy.AUTO, true);
    }

    /**
     * 创建 JDBC outbox 仓储。
     *
     * @param jdbcOperations JDBC 操作入口
     * @param objectMapper JSON 序列化入口
     * @param tableName outbox 表名
     * @param claimTransactions 抢占事务模板（建议 {@code PROPAGATION_REQUIRES_NEW}），必须与
     *                          {@code jdbcOperations} 使用同一个数据源；为 {@code null} 时无法使用 SKIP LOCKED
     * @param claimStrategy 抢占方式，为 {@code null} 时按 {@link OutboxClaimStrategy#AUTO}
     * @param strictOrdering 表中存在 {@code ordering_key} 列时是否启用同键严格顺序
     */
    public JdbcOutboxMessageRepository(JdbcOperations jdbcOperations, ObjectMapper objectMapper, String tableName,
                                       TransactionOperations claimTransactions, OutboxClaimStrategy claimStrategy,
                                       boolean strictOrdering) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        // Jackson 3 的 ObjectMapper 不可变且内置 Java 时间类型支持，直接共享即可。
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.tableName = safeTableName(tableName);
        this.claimOwner = "chaos-" + UUID.randomUUID();
        this.claimTransactions = claimTransactions;
        this.claimStrategy = claimStrategy == null ? OutboxClaimStrategy.AUTO : claimStrategy;
        this.strictOrdering = strictOrdering;
        if (this.claimStrategy == OutboxClaimStrategy.SKIP_LOCKED && claimTransactions == null) {
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "outbox 抢占方式配置为 skip-locked，但没有管理 outbox 数据源的事务管理器",
                    List.of("FOR UPDATE SKIP LOCKED 的行锁只在事务内有效，需要与 outbox 数据源对应的 PlatformTransactionManager",
                            "KafkaTransactionManager 等不管理该数据源的事务管理器不会被使用"),
                    List.of("引入 spring-boot-starter-jdbc 或 MyBatis/JPA starter，注册管理 outbox 数据源的 "
                                    + "DataSourceTransactionManager / JdbcTransactionManager / JpaTransactionManager",
                            "或设置 chaos.mq.outbox.claim-strategy=auto / conditional-update")));
        }
    }

    /**
     * 限制可按 {@code chaos-payload-type} 消息头反序列化的载荷类型。
     *
     * <p>类型头来自 outbox 表，能写这张表的人可以指定 classpath 上的任意类交给 Jackson 绑定。配置包前缀后，
     * 只有这些包（含子包）以及 {@code java.lang}、{@code java.util}、{@code java.time}、{@code java.math} 下的类型会被
     * 还原成对象；其余类型与"类在当前实例不可加载"同样处理：原样透传 JSON，不实例化任何类。</p>
     *
     * @param packages 受信包前缀，如 {@code com.acme.order}；为 {@code null} 或空表示不限制（兼容默认）
     * @return 当前仓储
     * @since 4.4.0
     */
    public JdbcOutboxMessageRepository setTrustedPayloadPackages(Collection<String> packages) {
        if (packages == null) {
            this.trustedPayloadPackages = List.of();
            return this;
        }
        this.trustedPayloadPackages = packages.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(prefix -> !prefix.isEmpty())
                .map(prefix -> prefix.endsWith(".") ? prefix : prefix + ".")
                .toList();
        return this;
    }

    /**
     * 载荷类型是否允许按类型头反序列化。
     */
    boolean isTrustedPayloadType(String payloadType) {
        List<String> trusted = trustedPayloadPackages;
        if (trusted.isEmpty()) {
            return true;
        }
        for (String jdkPackage : ALWAYS_TRUSTED_PAYLOAD_PACKAGES) {
            if (payloadType.startsWith(jdkPackage)) {
                return true;
            }
        }
        for (String prefix : trusted) {
            if (payloadType.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 插入 outbox 消息。
     */
    @Override
    public void save(ReliableMessage message) {
        Object payload = message.message().payload();
        Map<String, String> headers = new LinkedHashMap<>(message.message().headers());
        // 类型头只能取自真实载荷：调用方透传的同名头（例如从消费到的消息复制）会决定出库时的反序列化类型。
        String payloadType = resolvePayloadType(payload);
        if (payloadType != null) {
            headers.put(MessageHeaders.PAYLOAD_TYPE, payloadType);
        } else {
            headers.remove(MessageHeaders.PAYLOAD_TYPE);
        }
        List<Object> params = new ArrayList<>();
        params.add(message.message().messageId());
        params.add(message.message().topic());
        params.add(message.message().tag());
        params.add(writeJson(payload));
        params.add(writeJson(headers));
        params.add(message.status().name());
        params.add(message.retryTimes());
        params.add(timestamp(message.nextRetryAt()));
        params.add(message.lastError());
        params.add(timestamp(message.createdAt()));
        params.add(timestamp(message.updatedAt()));
        if (orderingEnabled()) {
            params.add(orderingKey(headers));
            jdbcOperations.update("""
                            insert into %s (
                                message_id, topic, tag, payload_json, headers_json, status, retry_times,
                                next_retry_at, last_error, created_at, updated_at, ordering_key
                            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """.formatted(tableName),
                    params.toArray());
            return;
        }
        jdbcOperations.update("""
                        insert into %s (
                            message_id, topic, tag, payload_json, headers_json, status, retry_times,
                            next_retry_at, last_error, created_at, updated_at
                        ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.formatted(tableName),
                params.toArray());
    }

    /**
     * 取顺序键：空白视为无顺序键，超长截断。
     */
    static String orderingKey(Map<String, String> headers) {
        String key = headers.get(MessageHeaders.ORDERING_KEY);
        if (key == null || key.isBlank()) {
            return null;
        }
        return key.length() > ORDERING_KEY_MAX_LENGTH ? key.substring(0, ORDERING_KEY_MAX_LENGTH) : key;
    }

    /**
     * 根据消息 ID 查询 outbox 消息。
     */
    @Override
    public Optional<ReliableMessage> findByMessageId(String messageId) {
        try {
            ReliableMessage message = jdbcOperations.queryForObject("""
                            select message_id, topic, tag, payload_json, headers_json, status, retry_times,
                                   next_retry_at, last_error, created_at, updated_at
                              from %s
                             where message_id = ?
                            """.formatted(tableName),
                    mapper(),
                    messageId);
            return Optional.ofNullable(message);
        } catch (EmptyResultDataAccessException ex) {
            // 只有“查不到”才返回空；连接失败等异常继续抛出，避免被误判为消息不存在。
            return Optional.empty();
        }
    }

    /**
     * 查询到期可派发消息。
     */
    @Override
    public List<ReliableMessage> findDueMessages(Instant now, int limit) {
        return jdbcOperations.query("""
                        select message_id, topic, tag, payload_json, headers_json, status, retry_times,
                               next_retry_at, last_error, created_at, updated_at
                          from %s
                         where status in (?, ?)
                           and (next_retry_at is null or next_retry_at <= ?)
                         order by next_retry_at asc, created_at asc
                         limit ?
                        """.formatted(tableName),
                mapper(),
                ReliableMessageStatus.PENDING.name(),
                ReliableMessageStatus.RETRYING.name(),
                timestamp(now),
                Math.max(limit, 1));
    }

    /**
     * 原子抢占到期消息。
     *
     * <p>先查询候选消息，再按 message_id、status、next_retry_at 条件更新为 SENDING。并发实例抢占同一条消息时，
     * 只有一个实例能更新成功；失败的实例跳过该消息，继续尝试候选窗口（limit 的 3 倍）中后面的消息，直到抢满 limit 条。</p>
     */
    @Override
    public List<ReliableMessage> claimDueMessages(Instant now, int limit) {
        return claimDueMessages(now, limit, null);
    }

    /**
     * 原子抢占到期消息，并回收发送超时消息。
     *
     * <p>回收 SENDING 消息时 {@code retry_times + 1}：否则每次发送都卡住的消息会被无限回收，永远进不了死信。</p>
     *
     * <p>使用 SKIP LOCKED 时，候选查询与状态更新在同一个短事务内完成，其他实例跳过已锁定的行；
     * 条件 UPDATE 仍然保留，即使事务管理器与数据源不匹配（锁未生效）也不会重复抢占。</p>
     */
    @Override
    public List<ReliableMessage> claimDueMessages(Instant now, int limit, Instant claimTimeoutAt) {
        if (useSkipLocked()) {
            List<ReliableMessage> claimed = claimTransactions.execute(
                    status -> doClaimDueMessages(now, limit, claimTimeoutAt, true));
            return claimed == null ? List.of() : claimed;
        }
        return doClaimDueMessages(now, limit, claimTimeoutAt, false);
    }

    private List<ReliableMessage> doClaimDueMessages(Instant now, int limit, Instant claimTimeoutAt,
                                                     boolean skipLocked) {
        int effectiveLimit = Math.max(limit, 1);
        // 多实例同时查询会拿到同一批候选：查询 limit 的若干倍作为候选窗口，条件更新失败（被其他实例抢走）时
        // 继续尝试窗口中后面的消息，直到抢满 limit 条，避免竞争失败的实例本轮只抢到 0 条。
        // SKIP LOCKED 下其他实例看不到已锁定的行，候选窗口等于 limit 即可，也避免多锁住用不到的行。
        int window = skipLocked
                ? effectiveLimit
                : (int) Math.min((long) effectiveLimit * CLAIM_CANDIDATE_FACTOR, Integer.MAX_VALUE);
        List<ClaimCandidate> rows = findClaimCandidates(now, window, claimTimeoutAt, skipLocked);
        List<ReliableMessage> claimed = new ArrayList<>();
        for (ClaimCandidate row : rows) {
            if (claimed.size() >= effectiveLimit) {
                break;
            }
            if (row.failure() != null) {
                log.warn("Outbox message {} payload cannot be deserialized, it will be retried with backoff: {}",
                        row.messageId(), describe(row.failure()));
            }
            ReliableMessage candidate = row.message();
            boolean reclaim = candidate.status() == ReliableMessageStatus.SENDING;
            ReliableMessage sending = reclaim ? candidate.reclaimed(now) : candidate.sending(now);
            int updated = jdbcOperations.update("""
                            update %s
                               set status = ?,
                                   retry_times = ?,
                                   claimed_at = ?,
                                   claim_owner = ?,
                                   updated_at = ?
                             where message_id = ?
                               and status = ?
                               and retry_times = ?
                               and (
                                   (status in (?, ?) and (next_retry_at is null or next_retry_at <= ?))
                                   or (status = ? and claimed_at is not null and claimed_at <= ?)
                               )
                            """.formatted(tableName),
                    sending.status().name(),
                    sending.retryTimes(),
                    timestamp(now),
                    claimOwner,
                    timestamp(sending.updatedAt()),
                    candidate.message().messageId(),
                    candidate.status().name(),
                    candidate.retryTimes(),
                    ReliableMessageStatus.PENDING.name(),
                    ReliableMessageStatus.RETRYING.name(),
                    timestamp(now),
                    ReliableMessageStatus.SENDING.name(),
                    timestamp(claimTimeoutAt));
            if (updated == 1) {
                claimed.add(sending);
            }
        }
        return claimed;
    }

    /**
     * 查询抢占候选。单行映射失败（字段类型变化、JSON 损坏）不会让整个查询失败，而是返回载荷为
     * {@link UnreadablePayload} 的候选：该行照常被抢占，由派发器按失败退避（{@code next_retry_at} 后移），
     * 不会永远排在最前阻塞所有派发；滚动发布期间能读取它的新实例仍可在重试时发送。
     */
    private List<ClaimCandidate> findClaimCandidates(Instant now, int limit, Instant claimTimeoutAt,
                                                     boolean skipLocked) {
        RowMapper<ClaimCandidate> candidateMapper = (rs, rowNum) -> {
            String messageId = rs.getString("message_id");
            ReliableMessageStatus status = ReliableMessageStatus.valueOf(rs.getString("status"));
            int retryTimes = rs.getInt("retry_times");
            try {
                return new ClaimCandidate(messageId, status, retryTimes, toReliableMessage(rs), null);
            } catch (RuntimeException ex) {
                return new ClaimCandidate(messageId, status, retryTimes, unreadableMessage(rs, ex), ex);
            }
        };
        boolean ordering = orderingEnabled();
        List<Object> params = new ArrayList<>();
        params.add(ReliableMessageStatus.PENDING.name());
        params.add(ReliableMessageStatus.RETRYING.name());
        params.add(timestamp(now));
        if (claimTimeoutAt != null) {
            params.add(ReliableMessageStatus.SENDING.name());
            params.add(timestamp(claimTimeoutAt));
        }
        if (ordering) {
            params.add(ReliableMessageStatus.PENDING.name());
            params.add(ReliableMessageStatus.RETRYING.name());
            params.add(ReliableMessageStatus.SENDING.name());
        }
        params.add(Math.max(limit, 1));
        return jdbcOperations.query(claimCandidateSql(tableName, claimTimeoutAt != null, ordering, skipLocked),
                candidateMapper, params.toArray());
    }

    /**
     * 生成抢占候选查询 SQL。
     *
     * @param table 表名
     * @param reclaimSending 是否同时回收发送超时的 SENDING 消息
     * @param ordering 是否排除同顺序键下仍有更早在途消息的候选
     * @param skipLocked 是否追加 {@code FOR UPDATE SKIP LOCKED}
     */
    static String claimCandidateSql(String table, boolean reclaimSending, boolean ordering, boolean skipLocked) {
        StringBuilder sql = new StringBuilder()
                .append("select message_id, topic, tag, payload_json, headers_json, status, retry_times,\n")
                .append("       next_retry_at, last_error, created_at, updated_at\n")
                .append("  from ").append(table).append(" o\n");
        if (reclaimSending) {
            sql.append(" where ((status in (?, ?) and (next_retry_at is null or next_retry_at <= ?))\n")
                    .append("        or (status = ? and claimed_at is not null and claimed_at <= ?))\n");
        } else {
            sql.append(" where status in (?, ?)\n")
                    .append("   and (next_retry_at is null or next_retry_at <= ?)\n");
        }
        if (ordering) {
            sql.append("   and (o.ordering_key is null or not exists (\n")
                    .append("        select 1 from ").append(table).append(" p\n")
                    .append("         where p.ordering_key = o.ordering_key\n")
                    .append("           and p.id < o.id\n")
                    .append("           and p.status in (?, ?, ?)))\n");
        }
        sql.append(" order by next_retry_at asc, created_at asc\n")
                .append(" limit ?");
        if (skipLocked) {
            sql.append("\n for update skip locked");
        }
        return sql.toString();
    }

    /**
     * 判断本次抢占是否使用 SKIP LOCKED；AUTO 模式下按数据库元数据探测一次并缓存，只在 PostgreSQL 上选择
     * （MySQL / MariaDB 的锁范围问题见 {@link OutboxClaimStrategy#AUTO}）。
     */
    boolean useSkipLocked() {
        if (claimStrategy == OutboxClaimStrategy.CONDITIONAL_UPDATE || claimTransactions == null) {
            return false;
        }
        if (claimStrategy == OutboxClaimStrategy.SKIP_LOCKED) {
            return true;
        }
        Boolean supported = skipLockedSupported;
        if (supported == null) {
            try {
                supported = Boolean.TRUE.equals(jdbcOperations.execute((ConnectionCallback<Boolean>) connection -> {
                    DatabaseMetaData metaData = connection.getMetaData();
                    return metaData != null && OutboxClaimStrategy.autoSelectsSkipLocked(
                            metaData.getDatabaseProductName(),
                            metaData.getDatabaseMajorVersion(),
                            metaData.getDatabaseMinorVersion());
                }));
            } catch (DataAccessException ex) {
                // 数据库暂不可用：本轮按条件 UPDATE 处理，下次再探测。
                return false;
            }
            skipLockedSupported = supported;
            log.info("Outbox claim strategy resolved to {}", supported ? "SKIP_LOCKED" : "CONDITIONAL_UPDATE");
        }
        return supported;
    }

    /**
     * 判断是否启用同键严格顺序：需要开关打开且表中同时存在 {@code ordering_key} 与 {@code id} 列，探测一次并缓存。
     */
    boolean orderingEnabled() {
        if (!strictOrdering) {
            return false;
        }
        Boolean present = orderingColumnPresent;
        if (present == null) {
            Set<String> columns;
            try {
                columns = jdbcOperations.query("select * from %s where 1 = 0".formatted(tableName),
                        (ResultSetExtractor<Set<String>>) rs -> {
                            ResultSetMetaData metaData = rs.getMetaData();
                            Set<String> names = new HashSet<>();
                            for (int i = 1; i <= metaData.getColumnCount(); i++) {
                                names.add(metaData.getColumnLabel(i).toLowerCase(Locale.ROOT));
                            }
                            return names;
                        });
            } catch (DataAccessException ex) {
                // 表暂不可访问：按无顺序键处理，下次再探测。
                return false;
            }
            boolean hasOrderingKey = columns != null && columns.contains("ordering_key");
            present = hasOrderingKey && columns.contains("id");
            if (hasOrderingKey && !present) {
                log.warn("Outbox table {} has ordering_key but no id column, strict ordering is disabled", tableName);
            }
            orderingColumnPresent = present;
        }
        return present;
    }

    /**
     * 构造载荷无法还原的候选消息：基础列照常读取，载荷替换为 {@link UnreadablePayload}，消息头尽量保留。
     */
    private ReliableMessage unreadableMessage(ResultSet rs, RuntimeException failure) throws SQLException {
        Map<String, String> headers;
        try {
            headers = readHeaders(rs.getString("headers_json"));
        } catch (RuntimeException ex) {
            headers = Map.of();
        }
        String error = "outbox message deserialize failed: " + describe(failure);
        MessageEnvelope<Object> envelope = new MessageEnvelope<>(
                rs.getString("message_id"),
                rs.getString("topic"),
                rs.getString("tag"),
                new UnreadablePayload(headers.get(MessageHeaders.PAYLOAD_TYPE), ReliableMessage.truncateError(error)),
                headers,
                instant(rs.getTimestamp("created_at"))
        );
        return new ReliableMessage(
                envelope,
                ReliableMessageStatus.valueOf(rs.getString("status")),
                rs.getInt("retry_times"),
                instant(rs.getTimestamp("next_retry_at")),
                rs.getString("last_error"),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("updated_at"))
        );
    }

    private static String describe(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return root.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private record ClaimCandidate(String messageId, ReliableMessageStatus status, int retryTimes,
                                  ReliableMessage message, RuntimeException failure) {
    }

    /**
     * 更新 outbox 消息状态。
     */
    @Override
    public void update(ReliableMessage message) {
        jdbcOperations.update("""
                        update %s
                           set status = ?,
                               retry_times = ?,
                               next_retry_at = ?,
                               claimed_at = ?,
                               claim_owner = ?,
                               last_error = ?,
                               updated_at = ?
                         where message_id = ?
                        """.formatted(tableName),
                message.status().name(),
                message.retryTimes(),
                timestamp(message.nextRetryAt()),
                message.status() == ReliableMessageStatus.SENDING ? timestamp(message.updatedAt()) : null,
                message.status() == ReliableMessageStatus.SENDING ? claimOwner : null,
                message.lastError(),
                timestamp(message.updatedAt()),
                message.message().messageId());
    }

    /**
     * 按 claim owner 回写派发结果。
     *
     * <p>只有状态仍为 SENDING 且 {@code claim_owner} 是当前实例时才更新。实例 A 卡住后被实例 B 回收并发送成功，
     * A 迟到的失败结果不会再把 SENT 覆盖成 RETRYING。</p>
     */
    @Override
    public boolean completeClaim(ReliableMessage message) {
        int updated = jdbcOperations.update("""
                        update %s
                           set status = ?,
                               retry_times = ?,
                               next_retry_at = ?,
                               claimed_at = null,
                               claim_owner = null,
                               last_error = ?,
                               updated_at = ?
                         where message_id = ?
                           and status = ?
                           and claim_owner = ?
                        """.formatted(tableName),
                message.status().name(),
                message.retryTimes(),
                timestamp(message.nextRetryAt()),
                message.lastError(),
                timestamp(message.updatedAt()),
                message.message().messageId(),
                ReliableMessageStatus.SENDING.name(),
                claimOwner);
        return updated == 1;
    }

    /**
     * 统计指定状态的消息条数。
     */
    @Override
    public long countByStatus(ReliableMessageStatus status) {
        Long count = jdbcOperations.queryForObject(
                "select count(*) from %s where status = ?".formatted(tableName), Long.class, status.name());
        return count == null ? 0L : count;
    }

    /**
     * 分批删除早于指定时间的 SENT 消息。
     *
     * <p>先按 {@code (status, updated_at)} 索引查出一批 message_id 再删除，避免 {@code DELETE ... LIMIT}
     * 在 MySQL、PostgreSQL、H2 之间语法不一致，也避免一次删除大量数据长时间锁表。</p>
     */
    @Override
    public int deleteSentMessagesBefore(Instant sentBefore, int limit) {
        return deleteByStatusBefore(ReliableMessageStatus.SENT, sentBefore, limit);
    }

    /**
     * 按状态分页查询可靠消息。
     */
    @Override
    public List<ReliableMessage> findByStatus(ReliableMessageStatus status, int offset, int limit) {
        Objects.requireNonNull(status, "status must not be null");
        return jdbcOperations.query("""
                        select message_id, topic, tag, payload_json, headers_json, status, retry_times,
                               next_retry_at, last_error, created_at, updated_at
                          from %s
                         where status = ?
                         order by updated_at desc, created_at desc
                         limit ? offset ?
                        """.formatted(tableName),
                mapper(),
                status.name(),
                Math.max(limit, 1),
                Math.max(offset, 0));
    }

    /**
     * 重放单条死信消息，重置为 PENDING 且 retry_times=0。
     */
    @Override
    public boolean replayDeadLetter(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            return false;
        }
        Instant now = Instant.now();
        int updated = jdbcOperations.update("""
                        update %s
                           set status = ?,
                               retry_times = 0,
                               next_retry_at = ?,
                               claimed_at = null,
                               claim_owner = null,
                               last_error = '',
                               updated_at = ?
                         where message_id = ?
                           and status = ?
                        """.formatted(tableName),
                ReliableMessageStatus.PENDING.name(),
                timestamp(now),
                timestamp(now),
                messageId,
                ReliableMessageStatus.DEAD_LETTER.name());
        return updated == 1;
    }

    /**
     * 批量重放死信消息。
     */
    @Override
    public int replayDeadLetters(int limit) {
        List<String> messageIds = jdbcOperations.queryForList("""
                        select message_id
                          from %s
                         where status = ?
                         order by updated_at asc
                         limit ?
                        """.formatted(tableName),
                String.class,
                ReliableMessageStatus.DEAD_LETTER.name(),
                Math.max(limit, 1));
        if (messageIds.isEmpty()) {
            return 0;
        }
        Instant now = Instant.now();
        int replayed = 0;
        int chunkSize = 500;
        for (int start = 0; start < messageIds.size(); start += chunkSize) {
            List<String> chunk = messageIds.subList(start, Math.min(start + chunkSize, messageIds.size()));
            String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            List<Object> params = new ArrayList<>(chunk.size() + 4);
            params.add(ReliableMessageStatus.PENDING.name());
            params.add(timestamp(now));
            params.add(timestamp(now));
            params.add(ReliableMessageStatus.DEAD_LETTER.name());
            params.addAll(chunk);
            replayed += jdbcOperations.update("""
                            update %s
                               set status = ?,
                                   retry_times = 0,
                                   next_retry_at = ?,
                                   claimed_at = null,
                                   claim_owner = null,
                                   last_error = '',
                                   updated_at = ?
                             where status = ?
                               and message_id in (%s)
                            """.formatted(tableName, placeholders),
                    params.toArray());
        }
        return replayed;
    }

    /**
     * 分批删除早于指定时间的 DEAD_LETTER 消息。
     */
    @Override
    public int deleteDeadLettersBefore(Instant updatedBefore, int limit) {
        Objects.requireNonNull(updatedBefore, "updatedBefore must not be null");
        return deleteByStatusBefore(ReliableMessageStatus.DEAD_LETTER, updatedBefore, limit);
    }

    private int deleteByStatusBefore(ReliableMessageStatus status, Instant updatedBefore, int limit) {
        List<String> messageIds = jdbcOperations.queryForList("""
                        select message_id
                          from %s
                         where status = ?
                           and updated_at < ?
                         order by updated_at asc
                         limit ?
                        """.formatted(tableName),
                String.class,
                status.name(),
                timestamp(updatedBefore),
                Math.max(limit, 1));
        if (messageIds.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        int chunkSize = 500;
        for (int start = 0; start < messageIds.size(); start += chunkSize) {
            List<String> chunk = messageIds.subList(start, Math.min(start + chunkSize, messageIds.size()));
            String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            List<Object> params = new ArrayList<>(chunk.size() + 1);
            params.add(status.name());
            params.addAll(chunk);
            deleted += jdbcOperations.update(
                    "delete from %s where status = ? and message_id in (%s)".formatted(tableName, placeholders),
                    params.toArray());
        }
        return deleted;
    }

    /**
     * 表名会直接拼进 SQL，只允许普通标识符（可带 schema 前缀），防止配置项变成注入入口。
     */
    static String safeTableName(String tableName) {
        return SqlIdentifiers.tableName(tableName, "chaos_mq_outbox", "outbox tableName");
    }

    private RowMapper<ReliableMessage> mapper() {
        return (rs, rowNum) -> toReliableMessage(rs);
    }

    private ReliableMessage toReliableMessage(ResultSet rs) throws SQLException {
        Map<String, String> headers = readHeaders(rs.getString("headers_json"));
        String payloadType = headers.get(MessageHeaders.PAYLOAD_TYPE);
        MessageEnvelope<Object> envelope = new MessageEnvelope<>(
                rs.getString("message_id"),
                rs.getString("topic"),
                rs.getString("tag"),
                readObject(rs.getString("payload_json"), payloadType),
                headers,
                instant(rs.getTimestamp("created_at"))
        );
        return new ReliableMessage(
                envelope,
                ReliableMessageStatus.valueOf(rs.getString("status")),
                rs.getInt("retry_times"),
                instant(rs.getTimestamp("next_retry_at")),
                rs.getString("last_error"),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("updated_at"))
        );
    }

    private static String resolvePayloadType(Object payload) {
        if (payload == null || payload instanceof String || payload instanceof byte[]
                || payload instanceof RawJsonPayload) {
            return null;
        }
        Class<?> type = payload.getClass();
        if (type.getName().startsWith("java.util.") && !Modifier.isPublic(type.getModifiers())) {
            if (Map.class.isAssignableFrom(type)) {
                return Map.class.getName();
            }
            if (List.class.isAssignableFrom(type)) {
                return List.class.getName();
            }
            if (Set.class.isAssignableFrom(type)) {
                return Set.class.getName();
            }
            if (Collection.class.isAssignableFrom(type)) {
                return Collection.class.getName();
            }
        }
        return type.getName();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("outbox message json serialize failed", ex);
        }
    }

    private Object readObject(String json, String payloadType) {
        if (json == null) {
            return null;
        }
        try {
            if (payloadType != null && !payloadType.isBlank()) {
                Class<?> targetType = null;
                if (isTrustedPayloadType(payloadType)) {
                    targetType = loadPayloadClass(payloadType);
                } else {
                    log.warn("Outbox payload type {} is outside chaos.mq.outbox.trusted-payload-packages, "
                            + "payload is passed through as raw JSON", payloadType);
                }
                if (targetType != null) {
                    return objectMapper.readValue(json, targetType);
                }
            }
            JsonNode node = objectMapper.readTree(json);
            if (node == null || node.isNull()) {
                return null;
            }
            if (node.isString()) {
                return node.asString();
            }
            // 载荷类在当前实例不可加载（滚动发布）或缺少类型头：原样透传 JSON，避免 JSON 序列化器再编码成字符串。
            return new RawJsonPayload(json);
        } catch (Exception ex) {
            throw new IllegalStateException("outbox payload json deserialize failed", ex);
        }
    }

    private static Class<?> loadPayloadClass(String payloadType) {
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null) {
            try {
                return Class.forName(payloadType, false, contextLoader);
            } catch (ClassNotFoundException ignored) {
                // fall back to repository class loader
            }
        }
        try {
            return Class.forName(payloadType, false, JdbcOutboxMessageRepository.class.getClassLoader());
        } catch (ClassNotFoundException ex) {
            return null;
        }
    }

    private Map<String, String> readHeaders(String json) {
        try {
            return objectMapper.readValue(json, STRING_MAP_TYPE);
        } catch (Exception ex) {
            throw new IllegalStateException("outbox headers json deserialize failed", ex);
        }
    }

    private Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
