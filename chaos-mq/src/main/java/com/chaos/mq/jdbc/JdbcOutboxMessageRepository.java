package com.chaos.mq.jdbc;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.reliable.ReliableMessage;
import com.chaos.mq.reliable.ReliableMessageStatus;
import java.lang.reflect.Modifier;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;

/**
 * 基于 JDBC 的 outbox 消息仓储。
 *
 * <p>该实现只负责可靠消息持久化，不直接依赖具体 MQ SDK。业务事务内保存 outbox 后，
 * 由 `ReliableMessageDispatcher` 异步读取并调用真实 `MessagePublisher`。</p>
 *
 * <p>多实例安全依赖两点：抢占使用带状态条件的 UPDATE（只有一个实例能更新成功）；回写结果使用
 * {@link #completeClaim}，要求 {@code claim_owner} 仍是当前实例。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcOutboxMessageRepository implements OutboxMessageRepository {

    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };

    private static final Pattern TABLE_NAME_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private final JdbcOperations jdbcOperations;

    private final ObjectMapper objectMapper;

    private final String tableName;

    private final String claimOwner;

    /**
     * 创建 JDBC outbox 仓储。
     *
     * @param jdbcOperations JDBC 操作入口
     * @param objectMapper JSON 序列化入口
     * @param tableName outbox 表名
     */
    public JdbcOutboxMessageRepository(JdbcOperations jdbcOperations, ObjectMapper objectMapper, String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        ObjectMapper copied = objectMapper.copy();
        this.objectMapper = copied == null ? objectMapper : copied.findAndRegisterModules();
        this.tableName = safeTableName(tableName);
        this.claimOwner = "chaos-" + UUID.randomUUID();
    }

    /**
     * 插入 outbox 消息。
     */
    @Override
    public void save(ReliableMessage message) {
        Object payload = message.message().payload();
        Map<String, String> headers = new LinkedHashMap<>(message.message().headers());
        String payloadType = resolvePayloadType(payload);
        if (payloadType != null) {
            headers.putIfAbsent(MessageHeaders.PAYLOAD_TYPE, payloadType);
        }
        jdbcOperations.update("""
                        insert into %s (
                            message_id, topic, tag, payload_json, headers_json, status, retry_times,
                            next_retry_at, last_error, created_at, updated_at
                        ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.formatted(tableName),
                message.message().messageId(),
                message.message().topic(),
                message.message().tag(),
                writeJson(payload),
                writeJson(headers),
                message.status().name(),
                message.retryTimes(),
                timestamp(message.nextRetryAt()),
                message.lastError(),
                timestamp(message.createdAt()),
                timestamp(message.updatedAt()));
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
     * 只有一个实例能更新成功；失败的实例跳过该消息。</p>
     */
    @Override
    public List<ReliableMessage> claimDueMessages(Instant now, int limit) {
        return claimDueMessages(now, limit, null);
    }

    /**
     * 原子抢占到期消息，并回收发送超时消息。
     *
     * <p>回收 SENDING 消息时 {@code retry_times + 1}：否则每次发送都卡住的消息会被无限回收，永远进不了死信。</p>
     */
    @Override
    public List<ReliableMessage> claimDueMessages(Instant now, int limit, Instant claimTimeoutAt) {
        List<ReliableMessage> candidates = findClaimCandidates(now, limit, claimTimeoutAt);
        List<ReliableMessage> claimed = new ArrayList<>();
        for (ReliableMessage candidate : candidates) {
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

    private List<ReliableMessage> findClaimCandidates(Instant now, int limit, Instant claimTimeoutAt) {
        if (claimTimeoutAt == null) {
            return findDueMessages(now, limit);
        }
        return jdbcOperations.query("""
                        select message_id, topic, tag, payload_json, headers_json, status, retry_times,
                               next_retry_at, last_error, created_at, updated_at
                          from %s
                         where (status in (?, ?) and (next_retry_at is null or next_retry_at <= ?))
                            or (status = ? and claimed_at is not null and claimed_at <= ?)
                         order by next_retry_at asc, created_at asc
                         limit ?
                        """.formatted(tableName),
                mapper(),
                ReliableMessageStatus.PENDING.name(),
                ReliableMessageStatus.RETRYING.name(),
                timestamp(now),
                ReliableMessageStatus.SENDING.name(),
                timestamp(claimTimeoutAt),
                Math.max(limit, 1));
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
        String value = tableName == null || tableName.isBlank() ? "chaos_mq_outbox" : tableName.trim();
        if (!TABLE_NAME_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("Illegal outbox table name: " + value);
        }
        return value;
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
        if (payload == null || payload instanceof String || payload instanceof byte[]) {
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
                Class<?> targetType = loadPayloadClass(payloadType);
                if (targetType != null) {
                    return objectMapper.readValue(json, targetType);
                }
            }
            JsonNode node = objectMapper.readTree(json);
            if (node == null || node.isNull()) {
                return null;
            }
            if (node.isTextual()) {
                return node.asText();
            }
            return json;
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
