package com.chaos.process.jdbc;

import com.chaos.process.saga.SagaInstance;
import com.chaos.process.saga.SagaStateRepository;
import com.chaos.process.saga.SagaStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Saga 状态存储的 JDBC 实现，表结构见 {@code db/chaos-process-schema-{h2,mysql,postgresql}.sql} 中的
 * {@code chaos_saga_instance}。
 *
 * <p>每次更新都带 {@code where version = ?} 条件，执行进程与恢复任务并发修改同一实例时只有一方成功。
 * 步骤名称以逗号拼接保存，{@code SagaDefinition} 已禁止步骤名包含逗号。引擎不会自动建表。</p>
 *
 * <p><b>独立事务：</b>Saga 进度必须在每一步之后立即对恢复任务可见，且不能随业务事务回滚。传入
 * {@code REQUIRES_NEW} 的 {@link TransactionOperations} 时，所有写入在独立事务中提交；否则写入会加入调用方事务——
 * 在 {@code @Transactional} 方法里执行 Saga 时，进程崩溃或业务回滚会让进度与 {@code COMPENSATION_FAILED}
 * 记录一并消失，恢复任务永远不会补偿已经生效的远程步骤。自动装配在存在事务管理器时总是传入独立事务模板。</p>
 *
 * <p><b>连接池要求：</b>独立事务需要在调用方事务占用的连接之外再借一个连接。在 {@code @Transactional} 方法里
 * 并发执行的 Saga 数达到连接池上限时，每个线程都持有一个连接并等待第二个，整个池会卡到借连接超时。
 * 连接池容量（如 HikariCP {@code maximum-pool-size}）必须大于这类并发 Saga 的数量，或把 Saga 放到事务外执行。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcSagaStateRepository implements SagaStateRepository {

    private static final Pattern TABLE_NAME_PATTERN =
            Pattern.compile("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)?");

    private static final String COLUMNS = "saga_id, saga_name, tenant_id, user_id, trace_id, status, "
            + "completed_steps, compensated_steps, context_data, last_error, attempts, version, created_at, updated_at";

    private final JdbcOperations jdbcOperations;

    private final String tableName;

    private final RowMapper<SagaInstance> rowMapper = this::mapRow;

    private final TransactionOperations writeTransaction;

    /**
     * 使用默认表名 {@code chaos_saga_instance} 创建存储。
     *
     * @param jdbcOperations JDBC 操作
     */
    public JdbcSagaStateRepository(JdbcOperations jdbcOperations) {
        this(jdbcOperations, "chaos_saga_instance");
    }

    /**
     * 创建存储。
     *
     * @param jdbcOperations JDBC 操作
     * @param tableName 表名，允许字母、数字、下划线及可选 schema 前缀
     */
    public JdbcSagaStateRepository(JdbcOperations jdbcOperations, String tableName) {
        this(jdbcOperations, tableName, null);
    }

    /**
     * 创建在独立事务中写入的存储。
     *
     * @param jdbcOperations JDBC 操作
     * @param tableName 表名，允许字母、数字、下划线及可选 schema 前缀
     * @param writeTransaction 写入使用的事务模板，传播行为应为 {@code REQUIRES_NEW}；为 {@code null} 时直接执行
     *        （加入调用方事务，仅适合在事务外执行 Saga 的应用）
     */
    public JdbcSagaStateRepository(JdbcOperations jdbcOperations, String tableName,
            TransactionOperations writeTransaction) {
        this.writeTransaction = writeTransaction;
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        if (tableName == null || !TABLE_NAME_PATTERN.matcher(tableName).matches()) {
            throw new IllegalArgumentException("illegal saga table name: " + tableName);
        }
        this.tableName = tableName;
    }

    @Override
    public void insert(SagaInstance instance) {
        write(() -> jdbcOperations.update("insert into " + tableName + " (" + COLUMNS
                        + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                instance.sagaId(), instance.sagaName(), instance.tenantId(), instance.userId(), instance.traceId(),
                instance.status().name(), join(instance.completedSteps()), join(instance.compensatedSteps()),
                instance.context(), instance.lastError(), instance.attempts(), instance.version(),
                Timestamp.from(instance.createdAt()), Timestamp.from(instance.updatedAt())));
    }

    @Override
    public boolean update(SagaInstance instance, long expectedVersion) {
        int updated = write(() -> jdbcOperations.update("update " + tableName
                        + " set status = ?, completed_steps = ?, compensated_steps = ?, context_data = ?,"
                        + " last_error = ?, attempts = ?, version = ?, updated_at = ? where saga_id = ? and version = ?",
                instance.status().name(), join(instance.completedSteps()), join(instance.compensatedSteps()),
                instance.context(), instance.lastError(), instance.attempts(), instance.version(),
                Timestamp.from(instance.updatedAt()), instance.sagaId(), expectedVersion));
        return updated == 1;
    }

    @Override
    public Optional<SagaInstance> findById(String sagaId) {
        List<SagaInstance> rows = jdbcOperations.query(
                "select " + COLUMNS + " from " + tableName + " where saga_id = ?", rowMapper, sagaId);
        return rows.stream().findFirst();
    }

    @Override
    public List<SagaInstance> findRecoverable(Instant staleBefore, int maxAttempts, int limit) {
        return jdbcOperations.query("select " + COLUMNS + " from " + tableName
                        + " where updated_at < ? and (status in (?, ?) or (status = ? and attempts < ?))"
                        + " order by updated_at limit ?",
                rowMapper, Timestamp.from(staleBefore), SagaStatus.RUNNING.name(), SagaStatus.COMPENSATING.name(),
                SagaStatus.COMPENSATION_FAILED.name(), maxAttempts, Math.max(limit, 1));
    }

    @Override
    public List<SagaInstance> findByStatus(SagaStatus status, int offset, int limit) {
        Objects.requireNonNull(status, "status must not be null");
        return jdbcOperations.query("select " + COLUMNS + " from " + tableName
                        + " where status = ? order by updated_at desc limit ? offset ?",
                rowMapper, status.name(), Math.max(limit, 1), Math.max(offset, 0));
    }

    @Override
    public int deleteTerminalBefore(Instant before, int limit) {
        Objects.requireNonNull(before, "before must not be null");
        List<String> sagaIds = jdbcOperations.queryForList("select saga_id from " + tableName
                        + " where status in (?, ?) and updated_at < ? order by updated_at asc limit ?",
                String.class, SagaStatus.COMPLETED.name(), SagaStatus.COMPENSATED.name(),
                Timestamp.from(before), Math.max(limit, 1));
        if (sagaIds.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        int chunkSize = 500;
        for (int start = 0; start < sagaIds.size(); start += chunkSize) {
            List<String> chunk = sagaIds.subList(start, Math.min(start + chunkSize, sagaIds.size()));
            String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            List<Object> params = new ArrayList<>(chunk.size() + 2);
            params.add(SagaStatus.COMPLETED.name());
            params.add(SagaStatus.COMPENSATED.name());
            params.addAll(chunk);
            deleted += write(() -> jdbcOperations.update("delete from " + tableName
                    + " where status in (?, ?) and saga_id in (" + placeholders + ")", params.toArray()));
        }
        return deleted;
    }

    private int write(IntSupplier work) {
        if (writeTransaction == null) {
            return work.getAsInt();
        }
        Integer result = writeTransaction.execute(status -> work.getAsInt());
        return result == null ? 0 : result;
    }

    private SagaInstance mapRow(ResultSet resultSet, int rowNumber) throws SQLException {
        return new SagaInstance(
                resultSet.getString("saga_id"),
                resultSet.getString("saga_name"),
                resultSet.getString("tenant_id"),
                resultSet.getString("user_id"),
                resultSet.getString("trace_id"),
                SagaStatus.valueOf(resultSet.getString("status")),
                split(resultSet.getString("completed_steps")),
                split(resultSet.getString("compensated_steps")),
                resultSet.getString("context_data"),
                resultSet.getString("last_error"),
                resultSet.getInt("attempts"),
                resultSet.getLong("version"),
                resultSet.getTimestamp("created_at").toInstant(),
                resultSet.getTimestamp("updated_at").toInstant());
    }

    private static String join(List<String> steps) {
        return String.join(",", steps);
    }

    private static List<String> split(String steps) {
        return steps == null || steps.isEmpty() ? List.of() : Arrays.asList(steps.split(","));
    }
}
