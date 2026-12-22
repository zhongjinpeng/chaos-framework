package com.chaos.audit.jdbc;

import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventQuery;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.StoredAuditEvent;
import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.result.PageResult;
import com.chaos.core.sql.SqlIdentifiers;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * 审计事件查询与过期清理，表结构与 {@link JdbcAuditEventPublisher} 相同。
 *
 * <p>登录日志按 {@code actionPrefix = "auth.login."} 查询，操作日志按 {@code "operation."} 查询。
 * 查询结果中的扩展属性是写入时已脱敏的值。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class JdbcAuditEventRepository {

    private static final TypeReference<Map<String, String>> ATTRIBUTES_TYPE = new TypeReference<>() {
    };

    private final JdbcOperations jdbcOperations;

    private final ObjectMapper objectMapper;

    private final String tableName;

    /**
     * 创建仓储。
     *
     * @param jdbcOperations JDBC 操作
     * @param objectMapper JSON 解析
     * @param tableName 表名，支持 {@code table} 或 {@code schema.table}
     */
    public JdbcAuditEventRepository(JdbcOperations jdbcOperations, ObjectMapper objectMapper, String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.tableName = SqlIdentifiers.tableName(tableName, "audit tableName");
    }

    /**
     * 分页查询，按发生时间倒序。
     *
     * <p>当 {@code query.tenantId()} 为空且当前线程 {@link RequestContext#tenantId()} 非空时，
     * 自动收口到当前租户，防止多租户环境下业务查询遗漏租户条件造成越权读取；当前租户非空而
     * {@code query.tenantId()} 指定了其他租户时直接拒绝（{@link CommonErrorCode#FORBIDDEN}）。
     * 跨租户管理后台查询请调用 {@link #findAcrossTenants(AuditEventQuery)}。</p>
     *
     * @param query 条件
     * @return 事件分页结果
     * @throws BizException 查询条件指定的租户与当前租户不一致
     */
    public PageResult<StoredAuditEvent> find(AuditEventQuery query) {
        Objects.requireNonNull(query, "query must not be null");
        String requestedTenantId = query.tenantId();
        String contextTenantId = RequestContext.tenantId();
        if (contextTenantId.isBlank()) {
            return doFind(query, requestedTenantId);
        }
        if (requestedTenantId != null && !requestedTenantId.isBlank() && !requestedTenantId.equals(contextTenantId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "Audit query tenant does not match the current tenant");
        }
        return doFind(query, contextTenantId);
    }

    /**
     * 跨租户管理端显式分页查询（不自动拼入当前线程 {@link RequestContext#tenantId()}，仅按 {@code query.tenantId()} 过滤）。
     *
     * @param query 条件
     * @return 事件分页结果
     */
    public PageResult<StoredAuditEvent> findAcrossTenants(AuditEventQuery query) {
        Objects.requireNonNull(query, "query must not be null");
        return doFind(query, query.tenantId());
    }

    private PageResult<StoredAuditEvent> doFind(AuditEventQuery query, String effectiveTenantId) {
        StringBuilder where = new StringBuilder(" from " + tableName + " where 1 = 1");
        List<Object> args = new ArrayList<>();
        condition(where, args, " and tenant_id = ?", effectiveTenantId);
        condition(where, args, " and principal_id = ?", query.principalId());
        if (query.actionPrefix() != null && !query.actionPrefix().isBlank()) {
            where.append(" and action like ? escape '!'");
            args.add(escapeLike(query.actionPrefix()) + "%");
        }
        if (query.outcome() != null) {
            where.append(" and outcome = ?");
            args.add(query.outcome().name());
        }
        if (query.from() != null) {
            where.append(" and occurred_at >= ?");
            args.add(Timestamp.from(query.from()));
        }
        if (query.to() != null) {
            where.append(" and occurred_at < ?");
            args.add(Timestamp.from(query.to()));
        }
        Long total = jdbcOperations.queryForObject("select count(*)" + where, Long.class, args.toArray());
        if (total == null || total == 0) {
            return new PageResult<>(List.of(), 0, query.page().pageNo(), query.page().pageSize());
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(query.page().pageSize());
        pageArgs.add(query.page().offset());
        List<StoredAuditEvent> records = jdbcOperations.query("select id, action, outcome, principal_id, tenant_id,"
                        + " client_id, trace_id, ip, uri, reason, occurred_at, attributes" + where
                        + " order by occurred_at desc, id desc limit ? offset ?",
                this::mapRow, pageArgs.toArray());
        return new PageResult<>(records, total, query.page().pageNo(), query.page().pageSize());
    }

    /**
     * 删除早于截止时间的事件，每次最多删除 {@code batchSize} 条（分批删除，避免长事务与锁表）。
     *
     * @param cutoff 截止时间
     * @param batchSize 每批条数
     * @return 删除条数
     */
    public int deleteBefore(Instant cutoff, int batchSize) {
        List<Object> ids = jdbcOperations.queryForList("select id from " + tableName
                + " where occurred_at < ? order by occurred_at limit ?", Object.class, Timestamp.from(cutoff),
                Math.max(batchSize, 1));
        if (ids.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(", ", ids.stream().map(id -> "?").toList());
        return jdbcOperations.update("delete from " + tableName + " where id in (" + placeholders + ")", ids.toArray());
    }

    private StoredAuditEvent mapRow(ResultSet rs, int row) throws SQLException {
        AuditEvent event = AuditEvent.builder(rs.getString("action"), AuditOutcome.valueOf(rs.getString("outcome")))
                .principalId(rs.getString("principal_id"))
                .tenantId(rs.getString("tenant_id"))
                .clientId(rs.getString("client_id"))
                .traceId(rs.getString("trace_id"))
                .ip(rs.getString("ip"))
                .uri(rs.getString("uri"))
                .reason(rs.getString("reason"))
                .occurredAt(rs.getTimestamp("occurred_at").toInstant())
                .attributes(attributes(rs.getString("attributes")))
                .build();
        return new StoredAuditEvent(rs.getString("id"), event);
    }

    private Map<String, String> attributes(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, ATTRIBUTES_TYPE);
        } catch (JacksonException ex) {
            return Map.of("_unreadable", json.length() > 200 ? json.substring(0, 200) : json);
        }
    }

    private static void condition(StringBuilder where, List<Object> args, String clause, String value) {
        if (value != null && !value.isBlank()) {
            where.append(clause);
            args.add(value);
        }
    }

    private static String escapeLike(String value) {
        // 用 '!' 作转义符：反斜杠在 MySQL 与 H2 / PostgreSQL 的字符串字面量中含义不同。
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
