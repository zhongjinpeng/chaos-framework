package com.chaos.service.task;

import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * 文件任务的 JDBC 存储，表结构见 {@code db/chaos-file-task-schema-{h2,mysql,postgresql}.sql}。引擎不会自动建表。
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcFileTaskRepository implements FileTaskRepository {

    private static final Pattern SAFE_TABLE_NAME =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private static final String COLUMNS = "task_id, task_type, tenant_id, owner_id, status, progress, file_name, "
            + "object_key, message, instance_id, created_at, updated_at";

    private final JdbcOperations jdbcOperations;

    private final String tableName;

    /**
     * 创建 JDBC 存储。
     *
     * @param jdbcOperations JDBC 操作
     * @param tableName 表名，允许字母、数字、下划线及可选 {@code schema.table} 前缀
     */
    public JdbcFileTaskRepository(JdbcOperations jdbcOperations, String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        if (tableName == null || !SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("illegal file task table name: " + tableName);
        }
        this.tableName = tableName;
    }

    @Override
    public void save(FileTask task) {
        Objects.requireNonNull(task, "task must not be null");
        int updated = updateExisting(task);
        if (updated == 0) {
            try {
                jdbcOperations.update("insert into " + tableName + " (" + COLUMNS
                                + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        task.taskId(), task.taskType(), task.tenantId(), task.ownerId(), task.status().name(),
                        task.progress(), task.fileName(), task.objectKey(), task.message(), task.instanceId(),
                        Timestamp.from(task.createdAt()), Timestamp.from(task.updatedAt()));
            } catch (DuplicateKeyException ex) {
                updateExisting(task);
            }
        }
    }

    @Override
    public boolean saveIfStatus(FileTask task, FileTaskStatus expected) {
        Objects.requireNonNull(task, "task must not be null");
        Objects.requireNonNull(expected, "expected must not be null");
        return jdbcOperations.update("update " + tableName + " set status = ?, progress = ?, file_name = ?, "
                        + "object_key = ?, message = ?, instance_id = coalesce(?, instance_id), updated_at = ? "
                        + "where task_id = ? and status = ?",
                task.status().name(), task.progress(), task.fileName(), task.objectKey(), task.message(),
                task.instanceId(), Timestamp.from(task.updatedAt()), task.taskId(), expected.name()) > 0;
    }

    private int updateExisting(FileTask task) {
        return jdbcOperations.update("update " + tableName + " set status = ?, progress = ?, file_name = ?, "
                        + "object_key = ?, message = ?, instance_id = coalesce(?, instance_id), updated_at = ? "
                        + "where task_id = ?",
                task.status().name(), task.progress(), task.fileName(), task.objectKey(), task.message(),
                task.instanceId(), Timestamp.from(task.updatedAt()), task.taskId());
    }

    @Override
    public Optional<FileTask> findById(String taskId) {
        return jdbcOperations.query("select " + COLUMNS + " from " + tableName + " where task_id = ?",
                this::mapRow, taskId).stream().findFirst();
    }

    @Override
    public int failStale(Instant staleBefore, String message, Instant now) {
        return failStale(staleBefore, staleBefore, message, now);
    }

    @Override
    public int failStale(Instant runningStaleBefore, Instant pendingStaleBefore, String message, Instant now) {
        Objects.requireNonNull(runningStaleBefore, "runningStaleBefore must not be null");
        Objects.requireNonNull(pendingStaleBefore, "pendingStaleBefore must not be null");
        Objects.requireNonNull(now, "now must not be null");
        return jdbcOperations.update("update " + tableName + " set status = ?, message = ?, updated_at = ? "
                        + "where (status = ? and updated_at < ?) or (status = ? and updated_at < ?)",
                FileTaskStatus.FAILED.name(), message, Timestamp.from(now),
                FileTaskStatus.RUNNING.name(), Timestamp.from(runningStaleBefore),
                FileTaskStatus.PENDING.name(), Timestamp.from(pendingStaleBefore));
    }

    @Override
    public int failActiveByInstance(String instanceId, String message, Instant now) {
        if (instanceId == null || instanceId.isBlank()) {
            return 0;
        }
        Objects.requireNonNull(now, "now must not be null");
        return jdbcOperations.update("update " + tableName + " set status = ?, message = ?, updated_at = ? "
                        + "where instance_id = ? and status in (?, ?)",
                FileTaskStatus.FAILED.name(), message, Timestamp.from(now),
                instanceId, FileTaskStatus.PENDING.name(), FileTaskStatus.RUNNING.name());
    }

    @Override
    public PageResult<FileTask> findBySubmitter(String tenantId, String userId, PageQuery page) {
        PageQuery query = page == null ? new PageQuery(1, 20) : page;
        List<Object> params = new ArrayList<>(4);
        StringBuilder where = new StringBuilder(" where ");
        if (tenantId == null || tenantId.isBlank()) {
            where.append("(tenant_id is null or tenant_id = '')");
        } else {
            where.append("tenant_id = ?");
            params.add(tenantId);
        }
        where.append(" and ");
        if (userId == null || userId.isBlank()) {
            where.append("(owner_id is null or owner_id = '')");
        } else {
            where.append("owner_id = ?");
            params.add(userId);
        }
        Long totalObj = jdbcOperations.queryForObject(
                "select count(*) from " + tableName + where, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj;
        if (total == 0L) {
            return PageResult.empty(query);
        }
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(query.pageSize());
        pageParams.add(query.offset());
        List<FileTask> records = jdbcOperations.query(
                "select " + COLUMNS + " from " + tableName + where
                        + " order by created_at desc, task_id desc limit ? offset ?",
                this::mapRow, pageParams.toArray());
        return new PageResult<>(records, total, query.pageNo(), query.pageSize());
    }

    @Override
    public PageResult<FileTask> findByStatus(FileTaskStatus status, PageQuery page) {
        PageQuery query = page == null ? new PageQuery(1, 20) : page;
        List<Object> params = new ArrayList<>(3);
        String where = "";
        if (status != null) {
            where = " where status = ?";
            params.add(status.name());
        }
        Long totalObj = jdbcOperations.queryForObject(
                "select count(*) from " + tableName + where, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj;
        if (total == 0L) {
            return PageResult.empty(query);
        }
        params.add(query.pageSize());
        params.add(query.offset());
        List<FileTask> records = jdbcOperations.query(
                "select " + COLUMNS + " from " + tableName + where
                        + " order by updated_at desc, task_id desc limit ? offset ?",
                this::mapRow, params.toArray());
        return new PageResult<>(records, total, query.pageNo(), query.pageSize());
    }

    @Override
    public List<FileTask> findExpiredBefore(Instant updatedBefore, int limit) {
        if (updatedBefore == null || limit <= 0) {
            return List.of();
        }
        int boundedLimit = Math.min(limit, 1_000);
        return jdbcOperations.query(
                "select " + COLUMNS + " from " + tableName
                        + " where status in (?, ?) and updated_at < ? order by updated_at asc limit ?",
                this::mapRow,
                FileTaskStatus.SUCCEEDED.name(),
                FileTaskStatus.FAILED.name(),
                Timestamp.from(updatedBefore),
                boundedLimit);
    }

    @Override
    public int deleteById(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return 0;
        }
        return jdbcOperations.update("delete from " + tableName + " where task_id = ? and status in (?, ?)",
                taskId, FileTaskStatus.SUCCEEDED.name(), FileTaskStatus.FAILED.name());
    }

    private FileTask mapRow(ResultSet resultSet, int rowNumber) throws SQLException {
        return new FileTask(
                resultSet.getString("task_id"),
                resultSet.getString("task_type"),
                resultSet.getString("tenant_id"),
                resultSet.getString("owner_id"),
                FileTaskStatus.valueOf(resultSet.getString("status")),
                resultSet.getInt("progress"),
                resultSet.getString("file_name"),
                resultSet.getString("object_key"),
                resultSet.getString("message"),
                resultSet.getString("instance_id"),
                resultSet.getTimestamp("created_at").toInstant(),
                resultSet.getTimestamp("updated_at").toInstant());
    }
}
