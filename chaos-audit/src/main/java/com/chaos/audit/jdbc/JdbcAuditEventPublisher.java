package com.chaos.audit.jdbc;

import com.chaos.core.sql.SqlIdentifiers;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.chaos.audit.AuditAttributeSanitizer;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.DefaultAuditAttributeSanitizer;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import com.chaos.core.id.IdGenerator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 基于 JDBC 的审计事件发布器。
 *
 * <p>该实现属于基础设施适配器，只依赖 `AuditEventPublisher` 端口和 Spring JDBC。
 * 默认不会被 `chaos-audit-starter` 装配，只有引用方引入 JDBC starter 并显式开启配置后才会落库。</p>
 *
 * <p>可靠性设计：</p>
 * <ul>
 *     <li><b>独立事务</b>：传入 {@code REQUIRES_NEW} 的 {@link TransactionOperations} 时，FAILURE/DENIED 审计写入不再加入调用方事务；SUCCESS 仍加入已有业务事务，避免回滚后留下成功记录。
 *     原实现同步加入业务事务，业务回滚时 FAILURE/DENIED 审计一起丢失；在 PostgreSQL 上审计 SQL 失败后
 *     外层事务进入 aborted 状态，即使异常被吞掉，后续业务 SQL 也全部失败。</li>
 *     <li><b>保存点隔离</b>：非 fail-fast 模式下加入调用方事务写入时使用保存点，审计写入失败只回滚到保存点，
 *     不会让 PostgreSQL 业务事务进入 aborted 状态。</li>
 *     <li><b>字段截断</b>：写入前按表结构长度截断，避免 MySQL 严格模式下超长 URI/reason 导致写入失败而丢审计。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcAuditEventPublisher implements AuditEventPublisher {

    /**
     * 默认审计表名。
     */
    public static final String DEFAULT_TABLE_NAME = "chaos_audit_event";

    private static final Logger log = LoggerFactory.getLogger(JdbcAuditEventPublisher.class);

    /**
     * 与 db/chaos-audit-schema.sql 保持一致的字段长度。
     */
    static final int ACTION_LENGTH = 128;
    static final int OUTCOME_LENGTH = 32;
    static final int IDENTIFIER_LENGTH = 128;
    static final int IP_LENGTH = 64;
    static final int URI_LENGTH = 512;
    static final int REASON_LENGTH = 512;

    private final JdbcOperations jdbcOperations;

    private final ObjectMapper objectMapper;

    private final AuditAttributeSanitizer attributeSanitizer;

    private final boolean failFast;

    private volatile AuditEventPublisher failureFallback;

    private final String tableName;

    private final String insertSql;

    private final TransactionOperations transactionOperations;

    private final IdGenerator idGenerator;

    /**
     * 使用默认表名和非 fail-fast 模式创建发布器。
     */
    public JdbcAuditEventPublisher(JdbcOperations jdbcOperations, ObjectMapper objectMapper) {
        this(jdbcOperations, objectMapper, DEFAULT_TABLE_NAME, false, new DefaultAuditAttributeSanitizer());
    }

    /**
     * 使用自定义表名和失败策略创建发布器。
     */
    public JdbcAuditEventPublisher(
            JdbcOperations jdbcOperations,
            ObjectMapper objectMapper,
            String tableName,
            boolean failFast) {
        this(jdbcOperations, objectMapper, tableName, failFast, new DefaultAuditAttributeSanitizer());
    }

    /**
     * 使用自定义脱敏器创建发布器，审计写入加入调用方当前事务（如有）。
     */
    public JdbcAuditEventPublisher(
            JdbcOperations jdbcOperations,
            ObjectMapper objectMapper,
            String tableName,
            boolean failFast,
            AuditAttributeSanitizer attributeSanitizer) {
        this(jdbcOperations, objectMapper, tableName, failFast, attributeSanitizer, null);
    }

    /**
     * 使用完整参数创建发布器。
     *
     * @param transactionOperations 审计写入使用的事务模板，推荐传播行为为 {@code REQUIRES_NEW}；
     *                              为 {@code null} 时直接执行（加入调用方事务）；SUCCESS 在已有事务时总是加入该事务
     */
    public JdbcAuditEventPublisher(
            JdbcOperations jdbcOperations,
            ObjectMapper objectMapper,
            String tableName,
            boolean failFast,
            AuditAttributeSanitizer attributeSanitizer,
            TransactionOperations transactionOperations) {
        this(jdbcOperations, objectMapper, tableName, failFast, attributeSanitizer, transactionOperations, null);
    }

    /**
     * 显式指定应用主键生成器；为 null 时保留数据库生成 ID 的兼容行为。
     * 应用主键模式要求表存在 BIGINT id 列，框架不自动更改数据库结构。
     */
    public JdbcAuditEventPublisher(
            JdbcOperations jdbcOperations,
            ObjectMapper objectMapper,
            String tableName,
            boolean failFast,
            AuditAttributeSanitizer attributeSanitizer,
            TransactionOperations transactionOperations,
            IdGenerator idGenerator) {
        this.idGenerator = idGenerator;
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.attributeSanitizer = Objects.requireNonNull(attributeSanitizer, "attributeSanitizer must not be null");
        this.failFast = failFast;
        this.tableName = SqlIdentifiers.tableName(tableName, "audit tableName");
        this.insertSql = buildInsertSql(this.tableName, idGenerator != null);
        this.transactionOperations = transactionOperations;
    }

    /**
     * 将审计事件写入数据库。
     */
    @Override
    public void publish(AuditEvent event) {
        publishWithOutcome(event);
    }

    @Override
    public boolean publishWithOutcome(AuditEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        try {
            // 成功审计不能先于业务提交；但在只读事务内（或失败/拒绝审计时）需走独立读写事务，避免只读连接写库失败。
            if (transactionOperations == null || (event.outcome() == AuditOutcome.SUCCESS
                    && TransactionSynchronizationManager.isActualTransactionActive()
                    && !TransactionSynchronizationManager.isCurrentTransactionReadOnly())) {
                insertInCallerTransaction(event);
            } else {
                transactionOperations.executeWithoutResult(status -> insert(event));
            }
        } catch (RuntimeException ex) {
            handlePublishFailure(event, ex);
            return false;
        }
        return true;
    }

    /**
     * 返回最终使用的审计表名，主要用于测试和运行时诊断。
     */
    public String tableName() {
        return tableName;
    }

    /**
     * 在调用方事务（如有）内写入审计。
     *
     * <p>非 fail-fast 模式下审计失败会被吞掉，但 PostgreSQL 等数据库会在语句失败后把整个事务标记为 aborted，
     * 业务提交随之以无关错误失败并掩盖根因。因此在实际事务中先建立保存点，写入失败时只回滚到保存点，
     * 业务事务保持可用。fail-fast 模式保持原语义：异常向上传播，由业务事务整体回滚。</p>
     */
    private void insertInCallerTransaction(AuditEvent event) {
        if (failFast || !TransactionSynchronizationManager.isActualTransactionActive()) {
            insert(event);
            return;
        }
        jdbcOperations.execute((ConnectionCallback<Void>) connection -> {
            if (connection.getAutoCommit()) {
                // 连接未参与事务（例如事务管理器未绑定该数据源），语句失败不会污染业务事务，直接写入。
                insert(event);
                return null;
            }
            Savepoint savepoint = connection.setSavepoint();
            try {
                insert(event);
            } catch (RuntimeException ex) {
                try {
                    connection.rollback(savepoint);
                } catch (SQLException rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                throw ex;
            }
            try {
                connection.releaseSavepoint(savepoint);
            } catch (SQLException ignored) {
                // 部分驱动（如 Oracle）不支持显式释放保存点，保存点会随事务结束自动释放。
            }
            return null;
        });
    }

    private void insert(AuditEvent event) {
        var arguments = new ArrayList<Object>();
        if (idGenerator != null) {
            arguments.add(idGenerator.nextId());
        }
        arguments.addAll(Arrays.asList(
                truncate(event.action(), ACTION_LENGTH),
                truncate(event.outcome().name(), OUTCOME_LENGTH),
                truncate(event.principalId(), IDENTIFIER_LENGTH),
                truncate(event.tenantId(), IDENTIFIER_LENGTH),
                truncate(event.clientId(), IDENTIFIER_LENGTH),
                truncate(event.traceId(), IDENTIFIER_LENGTH),
                truncate(event.ip(), IP_LENGTH),
                truncate(event.uri(), URI_LENGTH),
                truncate(event.reason(), REASON_LENGTH),
                Timestamp.from(event.occurredAt()),
                toJson(attributeSanitizer.sanitize(event.attributes()))
        ));
        if (jdbcOperations.update(insertSql, arguments.toArray()) != 1) {
            throw new org.springframework.dao.DataIntegrityViolationException("Audit event insert affected unexpected rows");
        }
    }

    /**
     * 按字符数截断；数据库字段长度以字符计（MySQL utf8mb4 VARCHAR、PostgreSQL VARCHAR 均如此）。
     */
    static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        if (value.length() <= maxLength) {
            return value;
        }
        int end = maxLength;
        if (Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    private String toJson(Map<String, String> attributes) {
        try {
            return objectMapper.writeValueAsString(attributes == null ? Map.of() : attributes);
        } catch (JacksonException ex) {
            throw new IllegalStateException("审计扩展属性序列化失败", ex);
        }
    }

    /**
     * 设置落库失败时的降级发布器（通常是日志发布器）。
     *
     * <p>未设置时落库失败只在应用日志里留下 action 和 traceId，事件本身（谁、对什么、结果如何）就丢了。
     * 设置后失败的事件完整地交给降级发布器，{@code fail-fast=true} 时不降级（异常直接抛给调用方）。</p>
     *
     * @param failureFallback 降级发布器，可为 {@code null}
     * @since 4.4.0
     */
    public void setFailureFallback(AuditEventPublisher failureFallback) {
        this.failureFallback = failureFallback;
    }

    private void handlePublishFailure(AuditEvent event, RuntimeException ex) {
        if (failFast) {
            throw ex;
        }
        AuditEventPublisher fallback = this.failureFallback;
        log.warn(
                "审计事件落库失败{}。action={} outcome={} tenantId={} principalId={} traceId={} exceptionType={}",
                fallback == null ? "" : "，已降级写入日志发布器",
                event.action(),
                event.outcome(),
                event.tenantId(),
                event.principalId(),
                event.traceId(),
                ex.getClass().getName()
        );
        if (fallback != null) {
            try {
                fallback.publish(event);
            } catch (RuntimeException fallbackEx) {
                log.warn("审计降级发布器同样失败。action={} traceId={} exceptionType={}",
                        event.action(), event.traceId(), fallbackEx.getClass().getName());
            }
        }
    }

    private static String buildInsertSql(String tableName, boolean applicationId) {
        return """
                INSERT INTO %s (
                    %saction,
                    outcome,
                    principal_id,
                    tenant_id,
                    client_id,
                    trace_id,
                    ip,
                    uri,
                    reason,
                    occurred_at,
                    attributes
                ) VALUES (%s?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.formatted(tableName, applicationId ? "id, " : "", applicationId ? "?, " : "").replaceAll("\\s+", " ").trim();
    }
}
