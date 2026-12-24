package com.chaos.audit.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tools.jackson.databind.ObjectMapper;
import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.DefaultAuditAttributeSanitizer;
import java.sql.Connection;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * JDBC 审计事件发布器测试。
 */
class JdbcAuditEventPublisherTest {

    @Test
    void applicationIdsWorkWithoutIdentityColumnsAndAuditSurvivesBusinessRollback() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:snowflake-audit;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE events (id BIGINT PRIMARY KEY, action VARCHAR(128), outcome VARCHAR(32), "
                + "principal_id VARCHAR(128), tenant_id VARCHAR(128), client_id VARCHAR(128), trace_id VARCHAR(128), "
                + "ip VARCHAR(64), uri VARCHAR(512), reason VARCHAR(512), occurred_at TIMESTAMP, attributes VARCHAR(4000))");
        var manager = new DataSourceTransactionManager(source);
        var independent = new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var ids = new java.util.concurrent.atomic.AtomicLong(9007199254740993L);
        var publisher = new JdbcAuditEventPublisher(jdbc, new ObjectMapper(), "events", true,
                new DefaultAuditAttributeSanitizer(), independent, ids::getAndIncrement);
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            publisher.publish(AuditEvent.builder(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.FAILURE)
                    .attributes(Map.of("password", "synthetic-secret")).build());
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT id FROM events", Long.class)).isEqualTo(9007199254740993L);
        assertThat(jdbc.queryForObject("SELECT attributes FROM events", String.class)).doesNotContain("synthetic-secret");
    }

    /**
     * 审计事件应完整写入表，并在落库前脱敏敏感扩展属性。
     */
    @Test
    void shouldPersistAuditEventAndSanitizeAttributes() throws Exception {
        JdbcTemplate jdbcTemplate = createJdbcTemplate();
        JdbcAuditEventPublisher publisher = new JdbcAuditEventPublisher(
                jdbcTemplate,
                new ObjectMapper(),
                "chaos_audit_event",
                true,
                new DefaultAuditAttributeSanitizer()
        );

        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("grantType", "password");
        attributes.put("password", "123456");
        AuditEvent event = AuditEvent.builder(AuditAction.AUTH_LOGIN_SUCCESS, AuditOutcome.SUCCESS)
                .principalId("1001")
                .tenantId("tenant-a")
                .clientId("client-a")
                .traceId("trace-1")
                .ip("127.0.0.1")
                .uri("/oauth2/token")
                .occurredAt(Instant.parse("2026-05-23T10:00:00Z"))
                .attributes(attributes)
                .build();

        publisher.publish(event);

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM chaos_audit_event WHERE trace_id = ?", "trace-1");
        assertThat(row.get("ACTION")).isEqualTo(AuditAction.AUTH_LOGIN_SUCCESS);
        assertThat(row.get("OUTCOME")).isEqualTo(AuditOutcome.SUCCESS.name());
        assertThat(row.get("PRINCIPAL_ID")).isEqualTo("1001");
        assertThat(row.get("TENANT_ID")).isEqualTo("tenant-a");
        assertThat(row.get("CLIENT_ID")).isEqualTo("client-a");
        assertThat(row.get("IP")).isEqualTo("127.0.0.1");
        assertThat(row.get("URI")).isEqualTo("/oauth2/token");
        assertThat(row.get("ATTRIBUTES").toString()).contains("\"grantType\":\"password\"");
        assertThat(row.get("ATTRIBUTES").toString()).contains("\"password\":\"******\"");
    }

    /**
     * 自定义表名必须经过白名单校验，避免配置被拼接成 SQL 注入入口。
     */
    @Test
    void shouldRejectUnsafeTableName() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource());

        assertThatThrownBy(() -> new JdbcAuditEventPublisher(
                jdbcTemplate,
                new ObjectMapper(),
                "chaos_audit_event;drop table users",
                true
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tableName");
    }

    /**
     * 超长字段必须截断后写入，不能因为 URI 或原因过长导致审计丢失。
     */
    @Test
    void shouldTruncateOverlongFields() throws Exception {
        JdbcTemplate jdbcTemplate = createJdbcTemplate();
        JdbcAuditEventPublisher publisher = new JdbcAuditEventPublisher(
                jdbcTemplate, new ObjectMapper(), "chaos_audit_event", true, new DefaultAuditAttributeSanitizer());
        AuditEvent event = AuditEvent.builder(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.FAILURE)
                .traceId("trace-long")
                .uri("/" + "a".repeat(2000))
                .reason("r".repeat(2000))
                .build();

        publisher.publish(event);

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM chaos_audit_event WHERE trace_id = ?", "trace-long");
        assertThat(row.get("URI").toString()).hasSize(512);
        assertThat(row.get("REASON").toString()).hasSize(512);
    }

    /**
     * 使用 REQUIRES_NEW 事务模板时，业务事务回滚不能带走审计记录。
     */
    @Test
    void auditShouldSurviveOuterTransactionRollbackWithIndependentTransaction() throws Exception {
        DataSource dataSource = dataSource();
        JdbcTemplate jdbcTemplate = createJdbcTemplate();
        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        JdbcAuditEventPublisher publisher = new JdbcAuditEventPublisher(
                new JdbcTemplate(dataSource), new ObjectMapper(), "chaos_audit_event", true,
                new DefaultAuditAttributeSanitizer(), requiresNew);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            publisher.publish(AuditEvent.builder(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.FAILURE)
                    .traceId("trace-rollback").build());
            status.setRollbackOnly();
        });

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chaos_audit_event WHERE trace_id = ?", Integer.class, "trace-rollback")).isEqualTo(1);
    }

    private static JdbcTemplate createJdbcTemplate() throws Exception {
        DataSource dataSource = dataSource();
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/chaos-audit-schema.sql"));
        }
        return new JdbcTemplate(dataSource);
    }

    private static DataSource dataSource() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:chaos_audit;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=true");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    @Test
    void successAuditRollsBackWithBusinessButCommitsOnSuccess() throws Exception {
        JdbcTemplate jdbc = createJdbcTemplate();
        var manager = new DataSourceTransactionManager(jdbc.getDataSource());
        var independent = new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var publisher = new JdbcAuditEventPublisher(jdbc, new ObjectMapper(), "chaos_audit_event", true,
                new DefaultAuditAttributeSanitizer(), independent);
        var event = AuditEvent.builder("business.change", AuditOutcome.SUCCESS).build();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            publisher.publish(event);
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM chaos_audit_event WHERE action='business.change'", Integer.class)).isZero();
        new TransactionTemplate(manager).executeWithoutResult(status -> publisher.publish(event));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM chaos_audit_event WHERE action='business.change'", Integer.class)).isEqualTo(1);
    }

    @Test
    void bestEffortFailureReportsFalseToAsyncWrapper() {
        var jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcOperations.class);
        org.mockito.Mockito.when(jdbc.update(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("secret"));
        var publisher = new JdbcAuditEventPublisher(jdbc, new ObjectMapper());
        assertThat(publisher.publishWithOutcome(AuditEvent.builder("test", AuditOutcome.FAILURE).build())).isFalse();
    }


    @Test
    void asyncMetricsCountRejectedJdbcWriteAsFailure() {
        var jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcOperations.class);
        org.mockito.Mockito.when(jdbc.update(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("secret"));
        var metrics = org.mockito.Mockito.mock(com.chaos.core.metrics.ChaosMetrics.class);
        try (var async = new com.chaos.audit.AsyncAuditEventPublisher(new JdbcAuditEventPublisher(jdbc, new ObjectMapper()), 8, metrics)) {
            async.publish(AuditEvent.builder("test", AuditOutcome.FAILURE).build());
        }
        org.mockito.Mockito.verify(metrics).increment(com.chaos.core.metrics.ChaosMeterNames.AUDIT_EVENTS,
                com.chaos.core.metrics.ChaosMeterNames.TAG_OUTCOME, "failed");
        org.mockito.Mockito.verify(metrics, org.mockito.Mockito.never()).increment(com.chaos.core.metrics.ChaosMeterNames.AUDIT_EVENTS,
                com.chaos.core.metrics.ChaosMeterNames.TAG_OUTCOME, "published");
    }

    /**
     * 非 fail-fast 模式下 SUCCESS 审计加入业务事务写入失败时，只回滚到保存点，业务事务仍可提交自己的写入。
     * 数据源代理模拟 PostgreSQL 语义：语句失败后事务进入 aborted 状态，除非回滚到保存点，否则后续语句和提交都会失败。
     */
    @Test
    void failedSuccessAuditDoesNotAbortBusinessTransactionWhenBestEffort() {
        DataSource dataSource = abortOnErrorDataSource(createSavepointSchema("savepoint_best_effort"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        var manager = new DataSourceTransactionManager(dataSource);
        var publisher = new JdbcAuditEventPublisher(jdbc, new ObjectMapper(), "narrow_events", false);

        boolean[] published = {true};
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.update("INSERT INTO biz (id) VALUES (?)", 1);
            published[0] = publisher.publishWithOutcome(
                    AuditEvent.builder("business.change", AuditOutcome.SUCCESS).build());
            jdbc.update("INSERT INTO biz (id) VALUES (?)", 2);
        });

        assertThat(published[0]).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biz", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM narrow_events", Integer.class)).isZero();
    }

    /**
     * fail-fast 模式保持原语义：审计写入失败向上传播，业务事务整体回滚。
     */
    @Test
    void failedSuccessAuditRollsBackBusinessTransactionWhenFailFast() {
        DataSource dataSource = abortOnErrorDataSource(createSavepointSchema("savepoint_fail_fast"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        var manager = new DataSourceTransactionManager(dataSource);
        var publisher = new JdbcAuditEventPublisher(jdbc, new ObjectMapper(), "narrow_events", true);

        assertThatThrownBy(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.update("INSERT INTO biz (id) VALUES (?)", 1);
            publisher.publish(AuditEvent.builder("business.change", AuditOutcome.SUCCESS).build());
        })).isInstanceOf(org.springframework.dao.DataAccessException.class);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biz", Integer.class)).isZero();
    }

    private static DataSource createSavepointSchema(String name) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE biz (id INT PRIMARY KEY)");
        // action 列故意过窄，发布器按 128 截断后仍超长，模拟审计写入失败。
        jdbc.execute("CREATE TABLE narrow_events (id BIGINT AUTO_INCREMENT PRIMARY KEY, action VARCHAR(4), "
                + "outcome VARCHAR(32), principal_id VARCHAR(128), tenant_id VARCHAR(128), client_id VARCHAR(128), "
                + "trace_id VARCHAR(128), ip VARCHAR(64), uri VARCHAR(512), reason VARCHAR(512), "
                + "occurred_at TIMESTAMP, attributes VARCHAR(4000))");
        return source;
    }

    /**
     * 包装数据源，模拟 PostgreSQL 的事务 aborted 语义。
     */
    private static DataSource abortOnErrorDataSource(DataSource target) {
        return (DataSource) java.lang.reflect.Proxy.newProxyInstance(
                JdbcAuditEventPublisherTest.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    Object result = invokeTarget(method, target, args);
                    return result instanceof Connection connection ? abortingConnection(connection) : result;
                });
    }

    private static Connection abortingConnection(Connection target) {
        boolean[] aborted = {false};
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                JdbcAuditEventPublisherTest.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "commit" -> {
                            if (aborted[0]) {
                                target.rollback();
                                aborted[0] = false;
                                throw new java.sql.SQLException("current transaction is aborted", "25P02");
                            }
                        }
                        case "rollback" -> aborted[0] = false;
                        default -> {
                        }
                    }
                    Object result = invokeTarget(method, target, args);
                    if (result instanceof java.sql.PreparedStatement statement) {
                        return abortingStatement(statement, target, aborted);
                    }
                    return result;
                });
    }

    private static java.sql.PreparedStatement abortingStatement(
            java.sql.PreparedStatement target, Connection connection, boolean[] aborted) {
        return (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
                JdbcAuditEventPublisherTest.class.getClassLoader(),
                new Class<?>[] {java.sql.PreparedStatement.class},
                (proxy, method, args) -> {
                    if (!method.getName().startsWith("execute")) {
                        return invokeTarget(method, target, args);
                    }
                    if (aborted[0]) {
                        throw new java.sql.SQLException("current transaction is aborted", "25P02");
                    }
                    try {
                        return invokeTarget(method, target, args);
                    } catch (java.sql.SQLException ex) {
                        if (!connection.getAutoCommit()) {
                            aborted[0] = true;
                        }
                        throw ex;
                    }
                });
    }

    private static Object invokeTarget(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    /**
     * 落库失败时事件完整地降级给兜底发布器；fail-fast 时不降级，异常直接抛出。
     */
    @Test
    void failedWriteFallsBackToTheConfiguredPublisher() {
        var jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcOperations.class);
        org.mockito.Mockito.when(jdbc.update(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));
        java.util.List<AuditEvent> fallback = new java.util.ArrayList<>();
        var publisher = new JdbcAuditEventPublisher(jdbc, new ObjectMapper());
        publisher.setFailureFallback(fallback::add);
        AuditEvent event = AuditEvent.builder("auth.login.failure", AuditOutcome.FAILURE).principalId("u1").build();

        assertThat(publisher.publishWithOutcome(event)).isFalse();

        assertThat(fallback).containsExactly(event);
    }
}
