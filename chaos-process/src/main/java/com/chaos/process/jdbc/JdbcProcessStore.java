package com.chaos.process.jdbc;

import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.process.ProcessActivity;
import com.chaos.process.ProcessDefinition;
import com.chaos.process.ProcessErrorCode;
import com.chaos.process.ProcessException;
import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessInstanceStatus;
import com.chaos.process.ProcessStore;
import com.chaos.process.ProcessTask;
import com.chaos.process.ProcessTaskStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 流程数据的 JDBC 存储，表结构见 {@code db/chaos-process-schema-{h2,mysql,postgresql}.sql}，引擎不会自动建表。
 *
 * <p>定义、实例、任务以 JSON 快照保存，查询与并发控制需要的字段（租户、状态、办理人、版本、时间）拆为索引列；
 * 候选人单独成表（{@code task_candidate}），待办查询按用户或角色走索引。</p>
 *
 * <p>“同一业务对象只有一个未结束实例”由唯一索引 {@code (tenant_id, process_code, business_type, business_id, running_marker)}
 * 保证：未结束的实例 {@code running_marker = 'RUNNING'}，结束后置为 {@code NULL}（主流数据库的唯一索引允许多个 NULL；
 * SQL Server 需改用过滤索引）。</p>
 *
 * <p>必须提供 {@link TransactionTemplate}：一次流程操作包含多条写入。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcProcessStore implements ProcessStore {

    private static final String RUNNING_MARKER = "RUNNING";

    private final JdbcOperations jdbc;

    private final ObjectMapper mapper;

    private final TransactionTemplate transactionTemplate;

    private final String prefix;

    /**
     * 创建 JDBC 存储。
     *
     * @param jdbc JDBC 操作
     * @param mapper JSON 序列化（会复制后注册 JSR-310 等模块，不修改传入实例）
     * @param transactionTemplate 事务模板
     * @param tablePrefix 表名前缀，默认 {@code chaos_process_}
     */
    public JdbcProcessStore(JdbcOperations jdbc, ObjectMapper mapper, TransactionTemplate transactionTemplate,
            String tablePrefix) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc must not be null");
        this.mapper = Objects.requireNonNull(mapper, "mapper must not be null").copy();
        this.mapper.findAndRegisterModules();
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "transactionTemplate must not be null");
        String value = tablePrefix == null || tablePrefix.isBlank() ? "chaos_process_" : tablePrefix;
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid process table prefix: " + value);
        }
        this.prefix = value;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return transactionTemplate.execute(status -> work.get());
    }

    @Override
    public Optional<ProcessDefinition> findDefinition(String tenantId, String code, int version) {
        return jdbc.query("select definition_json from " + table("definition")
                        + " where tenant_id = ? and process_code = ? and definition_version = ?",
                (rs, row) -> read(rs.getString(1), ProcessDefinition.class), sqlTenant(tenantId), code, version)
                .stream().findFirst();
    }

    @Override
    public Optional<ProcessDefinition> findLatestDefinition(String tenantId, String code) {
        List<ProcessDefinition> candidates = jdbc.query("select definition_json from " + table("definition")
                        + " where process_code = ? and tenant_id in (?, '')",
                (rs, row) -> read(rs.getString(1), ProcessDefinition.class), code, sqlTenant(tenantId));
        Comparator<ProcessDefinition> byVersion = Comparator.comparingInt(ProcessDefinition::version);
        return candidates.stream().filter(definition -> definition.tenantId() != null).max(byVersion)
                .or(() -> candidates.stream().filter(definition -> definition.tenantId() == null).max(byVersion));
    }

    @Override
    public void insertDefinition(ProcessDefinition definition) {
        jdbc.update("insert into " + table("definition")
                        + " (tenant_id, process_code, definition_version, definition_json) values (?, ?, ?, ?)",
                sqlTenant(definition.tenantId()), definition.code(), definition.version(), json(definition));
    }

    @Override
    public boolean insertInstance(ProcessInstance instance) {
        try {
            jdbc.update("insert into " + table("instance") + " (instance_id, tenant_id, process_code, definition_version,"
                            + " business_type, business_id, status, running_marker, started_by, started_at, ended_at,"
                            + " version, instance_json) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    instance.id(), instance.tenantId(), instance.processCode(), instance.definitionVersion(),
                    instance.businessType(), instance.businessId(), instance.status().name(),
                    instance.status().ended() ? null : RUNNING_MARKER, instance.startedBy(),
                    timestamp(instance.startedAt()), timestamp(instance.endedAt()), instance.version(), json(instance));
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public boolean updateInstance(ProcessInstance instance, long expectedVersion) {
        return jdbc.update("update " + table("instance") + " set status = ?, running_marker = ?, ended_at = ?, version = ?,"
                        + " instance_json = ? where instance_id = ? and version = ?",
                instance.status().name(), instance.status().ended() ? null : RUNNING_MARKER,
                timestamp(instance.endedAt()), instance.version(), json(instance), instance.id(), expectedVersion) == 1;
    }

    @Override
    public Optional<ProcessInstance> findInstance(String instanceId) {
        return jdbc.query("select instance_json from " + table("instance") + " where instance_id = ?",
                (rs, row) -> read(rs.getString(1), ProcessInstance.class), instanceId).stream().findFirst();
    }

    @Override
    public void insertTask(ProcessTask task) {
        jdbc.update("insert into " + table("task") + " (task_id, instance_id, tenant_id, node_key, group_id, status,"
                        + " assignee_id, claim_expires_at, due_at, overdue, created_at, completed_at, version, task_json)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                task.id(), task.processInstanceId(), task.tenantId(), task.nodeKey(), task.groupId(),
                task.status().name(), task.assigneeId(), timestamp(task.claimExpiresAt()), timestamp(task.dueAt()),
                task.overdue(), timestamp(task.createdAt()), timestamp(task.completedAt()), task.version(), json(task));
        for (String userId : task.candidateUserIds()) {
            insertCandidate(task, "U", userId);
        }
        for (String roleCode : task.candidateRoleCodes()) {
            insertCandidate(task, "R", roleCode);
        }
    }

    @Override
    public boolean updateTask(ProcessTask task, long expectedVersion) {
        return jdbc.update("update " + table("task") + " set status = ?, assignee_id = ?, claim_expires_at = ?,"
                        + " due_at = ?, overdue = ?, completed_at = ?, version = ?, task_json = ?"
                        + " where task_id = ? and version = ?",
                task.status().name(), task.assigneeId(), timestamp(task.claimExpiresAt()), timestamp(task.dueAt()),
                task.overdue(), timestamp(task.completedAt()), task.version(), json(task), task.id(),
                expectedVersion) == 1;
    }

    @Override
    public Optional<ProcessTask> findTask(String taskId) {
        return jdbc.query("select task_json from " + table("task") + " where task_id = ?", this::taskRow, taskId)
                .stream().findFirst();
    }

    @Override
    public List<ProcessTask> findActiveTasks(String instanceId) {
        return jdbc.query("select task_json from " + table("task")
                        + " where instance_id = ? and status in (?, ?) order by created_at, task_id",
                this::taskRow, instanceId, ProcessTaskStatus.READY.name(), ProcessTaskStatus.CLAIMED.name());
    }

    @Override
    public List<ProcessTask> findGroupTasks(String groupId) {
        return jdbc.query("select task_json from " + table("task") + " where group_id = ? order by created_at, task_id",
                this::taskRow, groupId);
    }

    /**
     * 待办 = 指派给我且租约有效的任务 + 我或我的角色可领取的任务。两个分支互斥（已领取未过期 / 待领取或租约过期），
     * 用 {@code UNION ALL} 分别走 {@code (tenant_id, assignee_id, status)} 与 {@code (tenant_id, status, created_at)} 索引，
     * 避免 {@code OR} 条件让数据库扫描该租户的全部历史任务。UNION 只取 {@code task_id} 与 {@code created_at}，
     * 分页后再按主键回表读取 {@code task_json}（H2、MySQL、PostgreSQL 通用写法：派生表内 {@code limit ? offset ?}）。
     */
    @Override
    public PageResult<ProcessTask> findTodoTasks(String tenantId, String userId, Set<String> roleCodes, Instant now,
            PageQuery page) {
        List<Object> args = new ArrayList<>();
        String assigned = "select t.task_id, t.created_at from " + table("task") + " t"
                + " where t.tenant_id = ? and t.assignee_id = ? and t.status = ?"
                + " and (t.claim_expires_at is null or t.claim_expires_at > ?)";
        args.add(tenantId);
        args.add(userId);
        args.add(ProcessTaskStatus.CLAIMED.name());
        args.add(timestamp(now));
        StringBuilder candidateMatch = new StringBuilder("(c.candidate_type = 'U' and c.candidate_id = ?)");
        List<Object> candidateArgs = new ArrayList<>();
        candidateArgs.add(userId);
        if (!roleCodes.isEmpty()) {
            candidateMatch.append(" or (c.candidate_type = 'R' and c.candidate_id in (")
                    .append(String.join(", ", roleCodes.stream().map(role -> "?").toList())).append("))");
            candidateArgs.addAll(roleCodes);
        }
        String exists = " and exists (select 1 from " + table("task_candidate")
                + " c where c.task_id = t.task_id and (" + candidateMatch + "))";
        String ready = "select t.task_id, t.created_at from " + table("task") + " t"
                + " where t.tenant_id = ? and t.status = ?" + exists;
        args.add(tenantId);
        args.add(ProcessTaskStatus.READY.name());
        args.addAll(candidateArgs);
        String expired = "select t.task_id, t.created_at from " + table("task") + " t"
                + " where t.tenant_id = ? and t.status = ? and t.claim_expires_at <= ?" + exists;
        args.add(tenantId);
        args.add(ProcessTaskStatus.CLAIMED.name());
        args.add(timestamp(now));
        args.addAll(candidateArgs);
        String union = "(" + assigned + " union all " + ready + " union all " + expired + ") todo";
        // 先在只含 task_id / created_at 的窄结果上排序分页，再按主键取回本页的 task_json：
        // 派生表带着 CLOB 列时，MySQL 会把全部待办连同 JSON 物化到临时表后才能排序取页。
        String select = "select x.task_json from " + table("task")
                + " x join (select todo.task_id, todo.created_at from " + union + " order by todo.created_at desc, todo.task_id limit ? offset ?) p on p.task_id = x.task_id"
                + " order by p.created_at desc, p.task_id";
        Long total = jdbc.queryForObject("select count(*) from " + union, Long.class, args.toArray());
        if (total == null || total == 0) {
            return new PageResult<>(List.of(), 0, page.pageNo(), page.pageSize());
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<ProcessTask> records = jdbc.query(select, this::taskRow, pageArgs.toArray());
        return new PageResult<>(records, total, page.pageNo(), page.pageSize());
    }

    @Override
    public PageResult<ProcessTask> findDoneTasks(String tenantId, String userId, PageQuery page) {
        String where = " from " + table("task") + " where tenant_id = ? and assignee_id = ? and status = ?";
        return page("select task_json" + where + " order by completed_at desc, task_id", "select count(*)" + where,
                List.of(tenantId, userId, ProcessTaskStatus.COMPLETED.name()), page, this::taskRow);
    }

    @Override
    public PageResult<ProcessInstance> findStartedInstances(String tenantId, String userId, PageQuery page) {
        String where = " from " + table("instance") + " where tenant_id = ? and started_by = ?";
        return page("select instance_json" + where + " order by started_at desc, instance_id", "select count(*)" + where,
                List.of(tenantId, userId), page, (rs, row) -> read(rs.getString(1), ProcessInstance.class));
    }

    @Override
    public List<ProcessTask> findOverdueCandidates(Instant now, int limit) {
        return jdbc.query("select task_json from " + table("task") + " where status in (?, ?) and overdue = ?"
                        + " and due_at <= ? order by due_at limit ?",
                this::taskRow, ProcessTaskStatus.READY.name(), ProcessTaskStatus.CLAIMED.name(), false,
                timestamp(now), limit);
    }

    @Override
    public void insertActivity(ProcessActivity activity) {
        jdbc.update("insert into " + table("activity") + " (activity_id, instance_id, tenant_id, task_id, node_key,"
                        + " activity_type, operator_id, event_name, target_user_id, comment_text, occurred_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                activity.id(), activity.processInstanceId(), activity.tenantId(), activity.taskId(), activity.nodeKey(),
                activity.type().name(), activity.operatorId(), activity.event(), activity.targetUserId(),
                activity.comment(), timestamp(activity.occurredAt()));
    }

    @Override
    public List<ProcessActivity> findActivities(String instanceId) {
        return jdbc.query("select activity_id, tenant_id, instance_id, task_id, node_key, activity_type, operator_id,"
                        + " event_name, target_user_id, comment_text, occurred_at from " + table("activity")
                        + " where instance_id = ? order by occurred_at, seq",
                (rs, row) -> new ProcessActivity(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), ProcessActivity.Type.valueOf(rs.getString(6)), rs.getString(7),
                        rs.getString(8), rs.getString(9), rs.getString(10), rs.getTimestamp(11).toInstant()),
                instanceId);
    }

    @Override
    public Optional<ProcessRequest> findRequest(String tenantId, String requestId) {
        return jdbc.query("select request_type, entity_id, fingerprint from " + table("request")
                        + " where tenant_id = ? and request_id = ?",
                (rs, row) -> new ProcessRequest(tenantId, requestId, rs.getString(1), rs.getString(2), rs.getString(3)),
                tenantId, requestId).stream().findFirst();
    }

    @Override
    public void insertRequest(ProcessRequest request) {
        try {
            jdbc.update("insert into " + table("request") + " (tenant_id, request_id, request_type, entity_id, fingerprint)"
                            + " values (?, ?, ?, ?, ?)",
                    request.tenantId(), request.requestId(), request.type(), request.entityId(), request.fingerprint());
        } catch (DuplicateKeyException ex) {
            // 同一请求号被并发的另一个操作抢先使用：按业务冲突返回 409，本次操作随事务回滚。
            throw new ProcessException(ProcessErrorCode.PROCESS_REQUEST_CONFLICT);
        }
    }

    @Override
    public int purgeCompletedBefore(Instant before, int limit) {
        Objects.requireNonNull(before, "before must not be null");
        List<String> instanceIds = jdbc.queryForList("select instance_id from " + table("instance")
                        + " where status in (?, ?) and ended_at is not null and ended_at < ?"
                        + " order by ended_at asc limit ?",
                String.class,
                ProcessInstanceStatus.COMPLETED.name(),
                ProcessInstanceStatus.CANCELLED.name(),
                timestamp(before),
                Math.max(limit, 1));
        if (instanceIds.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        int chunkSize = 500;
        for (int start = 0; start < instanceIds.size(); start += chunkSize) {
            List<String> chunk = instanceIds.subList(start, Math.min(start + chunkSize, instanceIds.size()));
            String instancePlaceholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            List<String> taskIds = jdbc.queryForList(
                    "select task_id from " + table("task") + " where instance_id in (" + instancePlaceholders + ")",
                    String.class,
                    chunk.toArray());
            deleteRequestsByEntityIds("START", chunk);
            if (!taskIds.isEmpty()) {
                deleteRequestsByEntityIds("COMPLETE", taskIds);
                deleteByIds("task_candidate", "task_id", taskIds);
            }
            jdbc.update("delete from " + table("task") + " where instance_id in (" + instancePlaceholders + ")",
                    chunk.toArray());
            jdbc.update("delete from " + table("activity") + " where instance_id in (" + instancePlaceholders + ")",
                    chunk.toArray());
            List<Object> instanceParams = new ArrayList<>(chunk.size() + 2);
            instanceParams.add(ProcessInstanceStatus.COMPLETED.name());
            instanceParams.add(ProcessInstanceStatus.CANCELLED.name());
            instanceParams.addAll(chunk);
            deleted += jdbc.update("delete from " + table("instance")
                    + " where status in (?, ?) and instance_id in (" + instancePlaceholders + ")",
                    instanceParams.toArray());
        }
        return deleted;
    }

    private void deleteRequestsByEntityIds(String requestType, List<String> entityIds) {
        int chunkSize = 500;
        for (int start = 0; start < entityIds.size(); start += chunkSize) {
            List<String> chunk = entityIds.subList(start, Math.min(start + chunkSize, entityIds.size()));
            String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            List<Object> params = new ArrayList<>(chunk.size() + 1);
            params.add(requestType);
            params.addAll(chunk);
            jdbc.update("delete from " + table("request")
                    + " where request_type = ? and entity_id in (" + placeholders + ")", params.toArray());
        }
    }

    private void deleteByIds(String tableSuffix, String idColumn, List<String> ids) {
        int chunkSize = 500;
        for (int start = 0; start < ids.size(); start += chunkSize) {
            List<String> chunk = ids.subList(start, Math.min(start + chunkSize, ids.size()));
            String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            jdbc.update("delete from " + table(tableSuffix) + " where " + idColumn + " in (" + placeholders + ")",
                    chunk.toArray());
        }
    }

    private void insertCandidate(ProcessTask task, String type, String candidateId) {
        jdbc.update("insert into " + table("task_candidate") + " (task_id, tenant_id, candidate_type, candidate_id)"
                + " values (?, ?, ?, ?)", task.id(), task.tenantId(), type, candidateId);
    }

    private <T> PageResult<T> page(String select, String count, List<Object> args, PageQuery page,
            org.springframework.jdbc.core.RowMapper<T> rowMapper) {
        Long total = jdbc.queryForObject(count, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<T> records = total == null || total == 0 ? List.of()
                : jdbc.query(select + " limit ? offset ?", rowMapper, pageArgs.toArray());
        return new PageResult<>(records, total == null ? 0 : total, page.pageNo(), page.pageSize());
    }

    private ProcessTask taskRow(ResultSet rs, int row) throws SQLException {
        return read(rs.getString(1), ProcessTask.class);
    }

    private String table(String suffix) {
        return prefix + suffix;
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Process JSON serialization failed", ex);
        }
    }

    private <T> T read(String value, Class<T> type) {
        try {
            return mapper.readValue(value, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Process JSON deserialization failed", ex);
        }
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static String sqlTenant(String tenantId) {
        return tenantId == null ? "" : tenantId;
    }
}
