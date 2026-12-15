package com.chaos.mybatis.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.ContextSnapshot;
import com.chaos.core.context.RequestContext;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.mybatis.observability.SlowSqlMybatisInterceptor;
import com.chaos.tenant.TenantContext;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Invocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * 动态多数据源路由栈、多租户独立库/独立 Schema 路由、AOP 切面与慢 SQL 拦截器单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class DataSourceRouteAndSlowSqlTest {

    @AfterEach
    void tearDown() {
        DataSourceContextHolder.clear();
        TenantContext.clear();
        RequestContext.clear();
    }

    @Test
    void shouldSwitchAndRestoreNestedDataSourceRoutesViaAdvisorAndContextPropagation() {
        DataSourceRouteAdvisor advisor = new DataSourceRouteAdvisor();
        SampleReportService target = new SampleReportService();
        ProxyFactory factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvisor(advisor);
        SampleReportService proxy = (SampleReportService) factory.getProxy();

        assertThat(DataSourceContextHolder.peek()).isEmpty();
        assertThat(proxy.queryReplica()).isEqualTo("replica");
        assertThat(proxy.queryAnalyticsOverride()).isEqualTo("analytics");
        assertThat(DataSourceContextHolder.peek()).isEmpty();

        try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push("archive")) {
            ContextSnapshot captured = ContextPropagation.capture();
            DataSourceContextHolder.clear();
            try (ContextAccessor.Scope restored = ContextPropagation.restore(captured)) {
                assertThat(DataSourceContextHolder.peek()).contains("archive");
            }
        }
        assertThat(DataSourceContextHolder.peek()).isEmpty();
    }

    @Test
    void shouldRouteDatabaseTenantLazilyAndHonorExplicitDataSourceRouteOverride() throws Exception {
        DataSource primary = createNamedH2("primary");
        DataSource analytics = createNamedH2("analytics");
        Map<String, DataSource> dynamicTenants = new HashMap<>();
        dynamicTenants.put("acme", createNamedH2("db-acme"));
        dynamicTenants.put("globex", createNamedH2("db-globex"));

        AtomicInteger providerCalls = new AtomicInteger();
        TenantDataSourceProvider provider = tenantId -> {
            providerCalls.incrementAndGet();
            return Optional.ofNullable(dynamicTenants.get(tenantId));
        };

        try (ChaosDynamicRoutingDataSource routing = new ChaosDynamicRoutingDataSource(
                "primary",
                primary,
                Map.of("primary", primary, "analytics", analytics),
                provider)) {
            JdbcTemplate jdbc = new JdbcTemplate(routing);

            // 无租户与 SHARED_SCHEMA 模式均走主库
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("primary");
            TenantContext.set(new TenantDescriptor(
                    "acme", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.SHARED_SCHEMA));
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("primary");

            // DATABASE 模式自动路由到 tenant:acme / tenant:globex 并缓存已加载的数据源
            TenantContext.set(new TenantDescriptor(
                    "acme", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("db-acme");
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("db-acme");
            assertThat(providerCalls.get()).isEqualTo(1);

            // 显式 @DataSourceRoute 优先级高于租户默认路由
            try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push("analytics")) {
                assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("analytics");
            }

            TenantContext.set(new TenantDescriptor(
                    "globex", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("db-globex");

            // 未知租户必须 fail-closed 拒绝，不能静默回退主库导致跨租户串库
            TenantContext.set(new TenantDescriptor(
                    "unknown", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));
            assertThatThrownBy(routing::getConnection)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("unknown");
            assertThatThrownBy(() -> jdbc.queryForObject("select marker from ds_info", String.class))
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasRootCauseMessage("TenantDataSourceProvider returned empty DataSource for tenant [unknown]");
        }
    }

    @Test
    void shouldSwitchSchemaAndRestoreDefaultSchemaWhenConnectionReturnedToPool() throws Exception {
        String url = "jdbc:h2:mem:schema_iso_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        SingleConnectionDataSource pooledLikeDs = new SingleConnectionDataSource(url, "sa", "", true);
        try {
            JdbcTemplate rawJdbc = new JdbcTemplate(pooledLikeDs);
            rawJdbc.execute("create table ds_info (marker varchar(32))");
            rawJdbc.update("insert into ds_info values ('public-default')");
            rawJdbc.execute("create schema tenant_alpha");
            rawJdbc.execute("create table tenant_alpha.ds_info (marker varchar(32))");
            rawJdbc.update("insert into tenant_alpha.ds_info values ('alpha-only')");
            rawJdbc.execute("create schema tenant_beta");
            rawJdbc.execute("create table tenant_beta.ds_info (marker varchar(32))");
            rawJdbc.update("insert into tenant_beta.ds_info values ('beta-only')");

            ChaosDynamicRoutingDataSource routing = new ChaosDynamicRoutingDataSource(
                    "primary",
                    pooledLikeDs,
                    Map.of("primary", pooledLikeDs));
            routing.setTenantSchemaSwitcher(new DefaultTenantSchemaSwitcher("PUBLIC", id -> "tenant_" + id));
            JdbcTemplate jdbc = new JdbcTemplate(routing);

            TenantContext.set(new TenantDescriptor(
                    "alpha", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.SCHEMA));
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("alpha-only");

            TenantContext.set(new TenantDescriptor(
                    "beta", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.SCHEMA));
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("beta-only");

            // 清除租户后复用同一条底层物理连接，Schema 必须已在前一次 close 时自动恢复为 PUBLIC
            TenantContext.clear();
            RequestContext.clear();
            assertThat(jdbc.queryForObject("select marker from ds_info", String.class)).isEqualTo("public-default");
        } finally {
            pooledLikeDs.destroy();
        }
    }

    @Test
    void shouldSwitchPostgresAndMySqlSchemasSafelyAndRejectSqlInjectionIdentifiers() throws Exception {
        List<String> executedPgSql = new ArrayList<>();
        Connection pgConn = mockDialectConnection("jdbc:postgresql://localhost:5432/app", "public", executedPgSql);
        DefaultTenantSchemaSwitcher switcher = new DefaultTenantSchemaSwitcher();

        try (Connection wrapped = switcher.switchSchema(pgConn, "tenant_pg")) {
            assertThat(wrapped.toString()).contains("TenantSchemaRestoringConnection");
        }
        assertThat(executedPgSql).containsExactly("SET search_path TO tenant_pg", "SET search_path TO public");
        Mockito.verify(pgConn).close();

        List<String> executedMysqlSql = new ArrayList<>();
        Connection mysqlConn = mockDialectConnection("jdbc:mysql://localhost:3306/main_db", "main_db", executedMysqlSql);
        Mockito.when(mysqlConn.getCatalog()).thenReturn("main_db");
        try (Connection ignored = switcher.switchSchema(mysqlConn, "tenant_mysql")) {
            Mockito.verify(mysqlConn).setCatalog("tenant_mysql");
        }
        // 必须走 JDBC setCatalog 而不是 USE 语句，HikariCP 才能跟踪 catalog 并在归还时复位
        assertThat(executedMysqlSql).isEmpty();
        InOrder mysqlOrder = Mockito.inOrder(mysqlConn);
        mysqlOrder.verify(mysqlConn).setCatalog("tenant_mysql");
        mysqlOrder.verify(mysqlConn).setCatalog("main_db");
        mysqlOrder.verify(mysqlConn).close();

        assertThatThrownBy(() -> DefaultTenantSchemaSwitcher.validateSchemaIdentifier("tenant-a; DROP SCHEMA public"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DefaultTenantSchemaSwitcher.validateSchemaIdentifier(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * PostgreSQL 多条目 search_path 必须通过 SHOW search_path 捕获并原样恢复，而不是退化为单个 Schema。
     */
    @Test
    void shouldCaptureAndRestoreFullPostgresSearchPathVerbatim() throws Exception {
        List<String> executedSql = new ArrayList<>();
        Connection pgConn = mockDialectConnection("jdbc:postgresql://localhost:5432/app", "public", executedSql);
        Statement showStatement = Mockito.mock(Statement.class);
        ResultSet rs = Mockito.mock(ResultSet.class);
        Statement setStatement = Mockito.mock(Statement.class);
        Mockito.when(pgConn.createStatement()).thenReturn(showStatement, setStatement);
        Mockito.when(showStatement.executeQuery("SHOW search_path")).thenReturn(rs);
        Mockito.when(rs.next()).thenReturn(true);
        Mockito.when(rs.getString(1)).thenReturn("\"$user\", public, ext");
        Mockito.when(setStatement.execute(Mockito.anyString())).thenAnswer(inv -> {
            executedSql.add(inv.getArgument(0));
            return false;
        });
        PreparedStatement restore = Mockito.mock(PreparedStatement.class);
        Mockito.when(pgConn.prepareStatement("SELECT set_config('search_path', ?, false)")).thenReturn(restore);

        try (Connection ignored = new DefaultTenantSchemaSwitcher().switchSchema(pgConn, "tenant_pg")) {
            assertThat(executedSql).containsExactly("SET search_path TO tenant_pg");
        }

        InOrder order = Mockito.inOrder(restore, pgConn);
        order.verify(restore).setString(1, "\"$user\", public, ext");
        order.verify(restore).execute();
        order.verify(pgConn).close();
        Mockito.verify(pgConn, Mockito.never()).abort(Mockito.any());
    }

    /**
     * 恢复原 Schema 失败时必须先 abort 物理连接再 close，不能把绑定其他租户 Schema 的连接原样归还连接池。
     */
    @Test
    void shouldAbortConnectionWhenRestoringSchemaFails() throws Exception {
        Connection mysqlConn = mockDialectConnection("jdbc:mysql://localhost:3306/main_db", "main_db", new ArrayList<>());
        Mockito.when(mysqlConn.getCatalog()).thenReturn("main_db");
        java.sql.SQLException restoreFailure = new java.sql.SQLException("restore failed");
        Mockito.doNothing().doThrow(restoreFailure).when(mysqlConn).setCatalog(Mockito.anyString());

        Connection wrapped = new DefaultTenantSchemaSwitcher().switchSchema(mysqlConn, "tenant_mysql");
        assertThatThrownBy(wrapped::close).isSameAs(restoreFailure);

        InOrder order = Mockito.inOrder(mysqlConn);
        order.verify(mysqlConn).setCatalog("tenant_mysql");
        order.verify(mysqlConn).setCatalog("main_db");
        order.verify(mysqlConn).abort(Mockito.any());
        order.verify(mysqlConn).close();
    }

    @Test
    void shouldIncrementMetricWhenSqlExceedsThreshold() throws Throwable {
        AtomicInteger slowCount = new AtomicInteger();
        ChaosMetrics metrics = new ChaosMetrics() {
            @Override
            public void increment(String name, String... tags) {
                if (SlowSqlMybatisInterceptor.METRIC_SLOW_SQL.equals(name)) {
                    slowCount.incrementAndGet();
                }
            }
        };
        SlowSqlMybatisInterceptor interceptor = new SlowSqlMybatisInterceptor(Duration.ZERO, metrics);
        Executor executor = Mockito.mock(Executor.class);
        MappedStatement statement = Mockito.mock(MappedStatement.class);
        Mockito.when(statement.getId()).thenReturn("com.chaos.sample.OrderMapper.selectPage");
        Invocation invocation = new Invocation(
                executor,
                Executor.class.getMethod("update", MappedStatement.class, Object.class),
                new Object[]{statement, new Object()});

        interceptor.intercept(invocation);
        assertThat(slowCount.get()).isEqualTo(1);
    }

    private static DataSource createNamedH2(String marker) {
        String url = "jdbc:h2:mem:route_" + marker + "_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("create table ds_info (marker varchar(32))");
        jdbc.update("insert into ds_info values (?)", marker);
        return ds;
    }

    private static Connection mockDialectConnection(String url, String currentSchema, List<String> sqlRecorder)
            throws Exception {
        Connection conn = Mockito.mock(Connection.class);
        DatabaseMetaData metaData = Mockito.mock(DatabaseMetaData.class);
        Statement statement = Mockito.mock(Statement.class);
        Mockito.when(conn.getMetaData()).thenReturn(metaData);
        Mockito.when(metaData.getURL()).thenReturn(url);
        Mockito.when(conn.getSchema()).thenReturn(currentSchema);
        Mockito.when(conn.createStatement()).thenReturn(statement);
        Mockito.when(statement.execute(Mockito.anyString())).thenAnswer(inv -> {
            sqlRecorder.add(inv.getArgument(0));
            return false;
        });
        return conn;
    }

    @DataSourceRoute("replica")
    static class SampleReportService {

        public String queryReplica() {
            return DataSourceContextHolder.peek().orElse("default");
        }

        @DataSourceRoute("analytics")
        public String queryAnalyticsOverride() {
            return DataSourceContextHolder.peek().orElse("default");
        }
    }
}
