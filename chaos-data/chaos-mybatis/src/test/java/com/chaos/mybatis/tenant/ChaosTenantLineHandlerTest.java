package com.chaos.mybatis.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.chaos.core.context.RequestContext;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.datasource.DataSourceContextHolder;
import com.chaos.tenant.TenantContext;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import java.util.List;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.select.Select;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 多租户 SQL 改写处理器测试。
 */
class ChaosTenantLineHandlerTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        RequestContext.clear();
        DataSourceContextHolder.clear();
    }

    /**
     * 合法租户 ID 应生成租户条件。
     */
    @Test
    void shouldAppendTenantCondition() throws Exception {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(() -> "tenant-a", new ChaosMybatisProperties());

        assertThat(rewrite(handler, "select * from biz_order")).isEqualTo("SELECT * FROM biz_order WHERE tenant_id = 'tenant-a'");
    }

    /**
     * 处于 DATABASE 或 SCHEMA 物理隔离模式时应自动跳过 tenant_id 行条件拼接。
     */
    @Test
    void shouldSkipTenantColumnWhenDatabaseOrSchemaIsolationActive() throws Exception {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(new RequestContextTenantIdProvider(), routingProperties());

        TenantContext.set(new TenantDescriptor(
                "tenant_db", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));
        assertThat(handler.ignoreTable("biz_order")).isTrue();
        assertThat(rewrite(handler, "select * from biz_order")).isEqualTo("SELECT * FROM biz_order");

        TenantContext.set(new TenantDescriptor(
                "tenant_schema", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.SCHEMA));
        assertThat(handler.ignoreTable("biz_order")).isTrue();
        assertThat(rewrite(handler, "select * from biz_order")).isEqualTo("SELECT * FROM biz_order");

        TenantContext.set(new TenantDescriptor(
                "tenant_shared", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.SHARED_SCHEMA));
        assertThat(handler.ignoreTable("biz_order")).isFalse();
        assertThat(rewrite(handler, "select * from biz_order"))
                .isEqualTo("SELECT * FROM biz_order WHERE tenant_id = 'tenant_shared'");
    }

    /**
     * DATABASE 模式下显式 {@code @DataSourceRoute} 覆盖租户路由时，SQL 落在共享数据源上，必须保留 tenant_id 条件。
     */
    @Test
    void shouldKeepTenantConditionWhenExplicitRouteOverridesTenantRoute() throws Exception {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(new RequestContextTenantIdProvider(), routingProperties());
        RequestContext.setTenantId("tenant_db");
        TenantContext.set(new TenantDescriptor(
                "tenant_db", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));

        try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push("reporting")) {
            assertThat(handler.ignoreTable("biz_order")).isFalse();
            assertThat(rewrite(handler, "select * from biz_order"))
                    .isEqualTo("SELECT * FROM biz_order WHERE tenant_id = 'tenant_db'");
        }
        try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push("tenant:tenant_other")) {
            assertThat(handler.ignoreTable("biz_order")).isFalse();
        }
        try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push("tenant:tenant_db")) {
            assertThat(handler.ignoreTable("biz_order")).isTrue();
        }
        assertThat(handler.ignoreTable("biz_order")).isTrue();
    }

    /**
     * 未开启 routing-enabled 时连接一定落在共享主库：即使租户描述是 DATABASE / SCHEMA，也必须保留 tenant_id 条件。
     */
    @Test
    void shouldKeepTenantConditionWhenRoutingDisabled() throws Exception {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(new RequestContextTenantIdProvider(), new ChaosMybatisProperties());
        RequestContext.setTenantId("tenant_db");
        TenantContext.set(new TenantDescriptor(
                "tenant_db", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));

        assertThat(handler.ignoreTable("biz_order")).isFalse();
        assertThat(rewrite(handler, "select * from biz_order"))
                .isEqualTo("SELECT * FROM biz_order WHERE tenant_id = 'tenant_db'");
    }

    /**
     * 路由解析器没有给出路由键（例如自定义解析器把该租户放回共享库）时，连接落在主库，不能跳过租户条件。
     */
    @Test
    void shouldKeepTenantConditionWhenResolverYieldsNoRoute() {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(
                new RequestContextTenantIdProvider(), routingProperties(), null, java.util.Optional::empty);
        RequestContext.setTenantId("tenant_db");
        TenantContext.set(new TenantDescriptor(
                "tenant_db", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));

        assertThat(handler.ignoreTable("biz_order")).isFalse();
    }

    /**
     * 自定义路由解析器给出的路由键与显式路由一致时，连接走租户自己的库，跳过租户条件。
     */
    @Test
    void shouldCompareExplicitRouteWithConfiguredResolver() {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(
                new RequestContextTenantIdProvider(), routingProperties(), null,
                () -> java.util.Optional.of("vip-db"));
        TenantContext.set(new TenantDescriptor(
                "tenant_db", TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.DATABASE));

        try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push("vip-db")) {
            assertThat(handler.ignoreTable("biz_order")).isTrue();
        }
        try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push("tenant:tenant_db")) {
            assertThat(handler.ignoreTable("biz_order")).isFalse();
        }
    }

    private static ChaosMybatisProperties routingProperties() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.getTenant().setRoutingEnabled(true);
        return properties;
    }

    /**
     * 忽略表与前缀匹配必须自动剥离反引号、双引号、Schema 前缀并忽略大小写。
     */
    @Test
    void shouldNormalizeQuotesSchemaPrefixAndCaseInIgnoreTable() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.getTenant().setIgnoreTablePrefixes(List.of("sys_"));
        properties.getTenant().setIgnoreTables(List.of("global_region"));
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(() -> "tenant-a", properties);

        assertThat(handler.ignoreTable("`sys_user`")).isTrue();
        assertThat(handler.ignoreTable("\"SYS_DICT\"")).isTrue();
        assertThat(handler.ignoreTable("public.`SYS_CONFIG`")).isTrue();
        assertThat(handler.ignoreTable("public.\"GLOBAL_REGION\"")).isTrue();
        assertThat(handler.ignoreTable(" ")).isTrue();
        assertThat(handler.ignoreTable("public.\"biz_order\"")).isFalse();
    }

    /**
     * 带单引号的租户 ID 不能改写 SQL，应被白名单直接拒绝。
     */
    @Test
    void shouldRejectInjectedTenantId() {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(() -> "x' OR '1'='1", new ChaosMybatisProperties());

        assertThatThrownBy(handler::getTenantId)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Illegal tenant id");
    }

    /**
     * 非法租户的错误信息给出修复方式，但不回显租户值本身（可能是注入载荷）。
     */
    @Test
    void illegalTenantMessageShouldBeActionableWithoutEchoingValue() {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(() -> "x' OR '1'='1", new ChaosMybatisProperties());

        assertThatThrownBy(handler::getTenantId)
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("怎么修：")
                .hasMessageContaining("chaos.mybatis.tenant.id-pattern")
                .hasMessageNotContaining("OR '1'='1");
    }

    /**
     * 放宽白名单后仍必须转义，不能产生注入。
     */
    @Test
    void shouldEscapeWhenPatternIsRelaxed() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.getTenant().setIdPattern(".*");
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(() -> "x' OR '1'='1", properties);

        assertThat(handler.getTenantId().toString()).isEqualTo("'x'' OR ''1''=''1'");
    }

    /**
     * 提供者返回 null 时按缺失租户处理，默认拒绝。
     */
    @Test
    void shouldDenyWhenTenantIdIsNull() {
        ChaosTenantLineHandler handler = new ChaosTenantLineHandler(() -> null, new ChaosMybatisProperties());

        assertThatThrownBy(handler::getTenantId).hasMessageContaining("Missing tenant id");
    }

    private static String rewrite(ChaosTenantLineHandler handler, String sql) throws Exception {
        TenantLineInnerInterceptor interceptor = new TenantLineInnerInterceptor(handler);
        Select select = (Select) CCJSqlParserUtil.parse(sql);
        return interceptor.parserSingle(select.toString(), null);
    }
}
