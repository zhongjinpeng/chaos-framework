package com.chaos.mq.jdbc;

import com.chaos.core.sql.DatabaseType;
import com.chaos.core.sql.SqlIdentifiers;
import com.chaos.mq.inbox.InboxRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 基于唯一约束的 JDBC Inbox 存储，表结构见 {@code db/chaos-mq-inbox-schema-{h2,mysql,postgresql}.sql}。
 *
 * <p>并发登记同一条消息时，数据库唯一索引让后到的事务等待先到的事务结束。PostgreSQL 上唯一约束冲突会使整个事务失效，
 * 因此使用 {@code on conflict do nothing}；其他数据库捕获唯一键冲突，冲突只回滚该语句，不影响事务。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class JdbcInboxRepository implements InboxRepository {

    /**
     * 默认表名。
     */
    public static final String DEFAULT_TABLE_NAME = "chaos_mq_inbox";

    private final JdbcOperations jdbcOperations;

    private final String tableName;

    private volatile DatabaseType databaseType = DatabaseType.UNKNOWN;

    /**
     * 创建 Inbox 存储。
     *
     * @param jdbcOperations JDBC 操作，必须与业务数据使用同一数据源
     * @param tableName 表名（支持 {@code schema.table}），为空时使用默认表名
     */
    public JdbcInboxRepository(JdbcOperations jdbcOperations, String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.tableName = safeTableName(tableName);
    }

    /**
     * 登记消息；必须在事务内调用，否则登记会先于业务提交，业务失败后重投的消息会被误判为已处理。
     *
     * @throws IllegalStateException 当前没有活动事务
     */
    @Override
    public boolean register(String consumerGroup, String topic, String messageId, Instant processedAt) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Inbox registration requires an active transaction");
        }
        String sql = "insert into " + tableName + " (consumer_group, topic, message_id, processed_at) values (?, ?, ?, ?)";
        Timestamp timestamp = Timestamp.from(processedAt);
        if (isPostgres()) {
            return jdbcOperations.update(sql + " on conflict (consumer_group, topic, message_id) do nothing",
                    consumerGroup, topic, messageId, timestamp) > 0;
        }
        try {
            return jdbcOperations.update(sql, consumerGroup, topic, messageId, timestamp) > 0;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public int deleteBefore(Instant processedBefore, int limit) {
        List<Long> ids = jdbcOperations.queryForList(
                "select id from " + tableName + " where processed_at < ? order by processed_at limit ?",
                Long.class, Timestamp.from(processedBefore), Math.max(limit, 1));
        if (ids.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(",", ids.stream().map(id -> "?").toList());
        return jdbcOperations.update("delete from " + tableName + " where id in (" + placeholders + ")", ids.toArray());
    }

    static String safeTableName(String tableName) {
        return SqlIdentifiers.tableName(tableName, DEFAULT_TABLE_NAME, "inbox tableName");
    }

    private boolean isPostgres() {
        // 识别失败时不缓存，下次重新识别：在 PostgreSQL 上误用普通 insert，遇到重复消息会让整个事务失效
        if (databaseType == DatabaseType.UNKNOWN) {
            databaseType = OutboxSchemaVerifier.databaseType(jdbcOperations);
        }
        return databaseType == DatabaseType.POSTGRESQL;
    }
}
