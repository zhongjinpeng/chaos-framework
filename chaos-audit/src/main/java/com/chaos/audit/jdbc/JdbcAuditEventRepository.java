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

    private static final int MAX_CURSOR_LIMIT = 500;

    private static final String SELECT_COLUMNS = "select id, action, outcome, principal_id, tenant_id,"
            + " client_id, trace_id, ip, uri, reason, occurred_at, attributes";

    private volatile boolean tenantRequired = true;

    private volatile Pagination pagination = Pagination.LIMIT_OFFSET;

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
     * 自动收口到当前租户，防止多租户环境下业务查询遗漏租户条件造成越权读取；两者都为空时默认拒绝
     * （见 {@link #setTenantRequired(boolean)}）；当前租户非空而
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
        return doFind(query, scopedTenantId(query.tenantId()));
    }

    /**
     * 游标分页查询，按发生时间倒序，返回游标之前（更早）的事件。
     *
     * <p>{@link #find(AuditEventQuery)} 每页都执行一次 {@code count(*)} 且用 offset 翻页，审计表上千万行后
     * 翻到深页会越来越慢。游标分页不统计总数，按 {@code (occurred_at, id)} 定位，翻页成本与页码无关。
     * 租户收口规则与 {@link #find(AuditEventQuery)} 相同；{@code query.page()} 被忽略。</p>
     *
     * @param query 条件
     * @param beforeOccurredAt 上一页最后一条的发生时间；首页传 {@code null}
     * @param beforeId 上一页最后一条的 ID；首页传 {@code null}
     * @param limit 返回条数上限，1 到 500
     * @return 事件列表；条数小于 {@code limit} 表示已到末尾
     * @throws BizException 租户条件不满足
     * @since 4.4.0
     */
    public List<StoredAuditEvent> findBefore(AuditEventQuery query, Instant beforeOccurredAt, String beforeId,
            int limit) {
        Objects.requireNonNull(query, "query must not be null");
        String tenantId = scopedTenantId(query.tenantId());
        List<Object> args = new ArrayList<>();
        StringBuilder where = where(query, tenantId, args);
        if (beforeOccurredAt != null) {
            Timestamp cursorTime = Timestamp.from(beforeOccurredAt);
            if (beforeId == null || beforeId.isBlank()) {
                where.append(" and occurred_at < ?");
                args.add(cursorTime);
            } else {
                where.append(" and (occurred_at < ? or (occurred_at = ? and id < ?))");
                args.add(cursorTime);
                args.add(cursorTime);
                args.add(idArgument(beforeId));
            }
        }
        args.add(Math.min(Math.max(limit, 1), MAX_CURSOR_LIMIT));
        return jdbcOperations.query(SELECT_COLUMNS + where + " order by occurred_at desc, id desc"
                + pagination.limitClause(), this::mapRow, args.toArray());
    }

    /**
     * 设置租户上下文和查询条件都没有租户时 {@link #find(AuditEventQuery)} 是否拒绝，默认拒绝。
     *
     * <p>4.4.0 之前这种情况会返回全部租户的审计：定时任务、消息消费者、漏了租户解析的接口里调用一次
     * {@code find} 就是跨租户读取。单租户应用（没有租户概念）可以关闭；确实要跨租户时调用
     * {@link #findAcrossTenants(AuditEventQuery)}。</p>
     *
     * @param tenantRequired 是否要求租户条件
     * @since 4.4.0
     */
    public void setTenantRequired(boolean tenantRequired) {
        this.tenantRequired = tenantRequired;
    }

    /**
     * 设置分页语法，默认 {@link Pagination#LIMIT_OFFSET}。
     *
     * @param pagination 分页语法
     * @since 4.4.0
     */
    public void setPagination(Pagination pagination) {
        this.pagination = pagination == null ? Pagination.LIMIT_OFFSET : pagination;
    }

    private String scopedTenantId(String requestedTenantId) {
        String contextTenantId = RequestContext.tenantId();
        boolean requested = requestedTenantId != null && !requestedTenantId.isBlank();
        if (contextTenantId.isBlank()) {
            if (!requested && tenantRequired) {
                throw new BizException(CommonErrorCode.FORBIDDEN,
                        "Audit query requires a tenant; use findAcrossTenants for cross-tenant queries");
            }
            return requestedTenantId;
        }
        if (requested && !requestedTenantId.equals(contextTenantId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "Audit query tenant does not match the current tenant");
        }
        return contextTenantId;
    }

    /**
     * 主键可能是数据库自增的数字，也可能是应用生成的字符串；数字按 long 绑定，避免 PostgreSQL 拒绝 bigint 与 varchar 比较。
     */
    private static Object idArgument(String id) {
        try {
            return Long.parseLong(id.trim());
        } catch (NumberFormatException ex) {
            return id;
        }
    }

    /**
     * 分页语法。
     *
     * @since 4.4.0
     */
    public enum Pagination {

        /**
         * {@code limit ? offset ?}：MySQL、PostgreSQL、H2、SQLite、达梦、人大金仓等。
         */
        LIMIT_OFFSET(" limit ?", " limit ? offset ?", false),

        /**
         * SQL 标准 {@code offset ? rows fetch next ? rows only}：Oracle 12c+、SQL Server 2012+、DB2、PostgreSQL、H2。
         */
        OFFSET_FETCH(" fetch first ? rows only", " offset ? rows fetch next ? rows only", true);

        private final String limitClause;

        private final String pageClause;

        private final boolean offsetFirst;

        Pagination(String limitClause, String pageClause, boolean offsetFirst) {
            this.limitClause = limitClause;
            this.pageClause = pageClause;
            this.offsetFirst = offsetFirst;
        }

        String limitClause() {
            return limitClause;
        }

        String pageClause() {
            return pageClause;
        }

        boolean offsetFirst() {
            return offsetFirst;
        }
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
        List<Object> args = new ArrayList<>();
        StringBuilder where = where(query, effectiveTenantId, args);
        Long total = jdbcOperations.queryForObject("select count(*)" + where, Long.class, args.toArray());
        if (total == null || total == 0) {
            return new PageResult<>(List.of(), 0, query.page().pageNo(), query.page().pageSize());
        }
        List<Object> pageArgs = new ArrayList<>(args);
        if (pagination.offsetFirst()) {
            pageArgs.add(query.page().offset());
            pageArgs.add(query.page().pageSize());
        } else {
            pageArgs.add(query.page().pageSize());
            pageArgs.add(query.page().offset());
        }
        List<StoredAuditEvent> records = jdbcOperations.query(SELECT_COLUMNS + where
                        + " order by occurred_at desc, id desc" + pagination.pageClause(),
                this::mapRow, pageArgs.toArray());
        return new PageResult<>(records, total, query.page().pageNo(), query.page().pageSize());
    }

    private StringBuilder where(AuditEventQuery query, String effectiveTenantId, List<Object> args) {
        StringBuilder where = new StringBuilder(" from " + tableName + " where 1 = 1");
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
        return where;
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
                + " where occurred_at < ? order by occurred_at" + pagination.limitClause(), Object.class, Timestamp.from(cutoff),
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
