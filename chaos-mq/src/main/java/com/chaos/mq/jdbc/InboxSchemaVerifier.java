package com.chaos.mq.jdbc;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * 启动时检查 inbox 表是否可访问，缺表时给出对应数据库的建表脚本路径。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class InboxSchemaVerifier {

    private InboxSchemaVerifier() {
    }

    /**
     * 检查 inbox 表。
     *
     * @param jdbcOperations JDBC 操作入口
     * @param tableName inbox 表名
     * @return 表不可访问时返回诊断信息
     */
    public static Optional<ChaosDiagnostic> verify(JdbcOperations jdbcOperations, String tableName) {
        Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        String table = JdbcInboxRepository.safeTableName(tableName);
        try {
            jdbcOperations.queryForObject("select count(*) from " + table + " where 1 = 0", Long.class);
            return Optional.empty();
        } catch (DataAccessException ex) {
            String script = OutboxSchemaVerifier.schemaScript(OutboxSchemaVerifier.databaseType(jdbcOperations))
                    .replace("outbox", "inbox");
            return Optional.of(new ChaosDiagnostic(
                    "inbox 表 " + table + " 不可访问，经可靠消费者包装的消息会全部消费失败",
                    List.of("数据库返回：" + OutboxSchemaVerifier.rootMessage(ex),
                            "chaos.mq.consumer.inbox.enabled=true 时消费去重记录写入该表"),
                    List.of("执行建表脚本 " + OutboxSchemaVerifier.SCHEMA_LOCATION + script
                                    + "（位于 chaos-mq jar 中）或把它加入 Flyway/Liquibase 迁移",
                            "表名不是默认值时同步配置 chaos.mq.consumer.inbox.table-name",
                            "暂不使用 inbox：设置 chaos.mq.consumer.inbox.enabled=false")));
        }
    }
}
