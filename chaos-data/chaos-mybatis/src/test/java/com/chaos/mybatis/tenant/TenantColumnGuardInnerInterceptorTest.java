package com.chaos.mybatis.tenant;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.plugins.IgnoreStrategy;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.chaos.core.exception.BizException;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.builder.StaticSqlSource;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 租户列写入校验测试。
 */
class TenantColumnGuardInnerInterceptorTest {

    private static final MybatisConfiguration CONFIGURATION = new MybatisConfiguration();

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(CONFIGURATION, ""), GuardedOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(CONFIGURATION, ""), NumericTenantOrder.class);
    }

    @Test
    void shouldRejectInsertWithForeignTenantId() {
        TenantColumnGuardInnerInterceptor guard = guard("tenant-a");
        GuardedOrder order = new GuardedOrder();
        order.tenantId = "tenant-b";

        assertThatThrownBy(() -> guard.beforeUpdate(null, statement(SqlCommandType.INSERT), order))
                .isInstanceOf(BizException.class);
    }

    @Test
    void shouldAllowInsertWithCurrentOrMissingTenantId() {
        TenantColumnGuardInnerInterceptor guard = guard("tenant-a");
        GuardedOrder own = new GuardedOrder();
        own.tenantId = "tenant-a";
        GuardedOrder unset = new GuardedOrder();

        assertThatCode(() -> guard.beforeUpdate(null, statement(SqlCommandType.INSERT), own)).doesNotThrowAnyException();
        assertThatCode(() -> guard.beforeUpdate(null, statement(SqlCommandType.INSERT), unset))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldRejectUpdateByIdAndBatchMovingRowsToAnotherTenant() {
        TenantColumnGuardInnerInterceptor guard = guard("tenant-a");
        GuardedOrder moved = new GuardedOrder();
        moved.tenantId = "tenant-b";

        assertThatThrownBy(() -> guard.beforeUpdate(null, statement(SqlCommandType.UPDATE), Map.of("et", moved)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> guard.beforeUpdate(null, statement(SqlCommandType.INSERT),
                Map.of("list", List.of(new GuardedOrder(), moved))))
                .isInstanceOf(BizException.class);
    }

    @Test
    void shouldCheckUpdateWrapperSetValues() {
        TenantColumnGuardInnerInterceptor guard = guard("tenant-a");
        UpdateWrapper<GuardedOrder> foreign = new UpdateWrapper<GuardedOrder>().set("tenant_id", "tenant-b");
        UpdateWrapper<GuardedOrder> own = new UpdateWrapper<GuardedOrder>().set("tenant_id", "tenant-a");
        UpdateWrapper<GuardedOrder> raw = new UpdateWrapper<GuardedOrder>().setSql("tenant_id = 'tenant-b'");
        foreign.setEntityClass(GuardedOrder.class);
        own.setEntityClass(GuardedOrder.class);
        raw.setEntityClass(GuardedOrder.class);

        assertThatThrownBy(() -> guard.beforeUpdate(null, statement(SqlCommandType.UPDATE), Map.of("ew", foreign)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> guard.beforeUpdate(null, statement(SqlCommandType.UPDATE), Map.of("ew", raw)))
                .isInstanceOf(BizException.class);
        assertThatCode(() -> guard.beforeUpdate(null, statement(SqlCommandType.UPDATE), Map.of("ew", own)))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldSkipWithoutCurrentTenantOrForIgnoredTables() {
        GuardedOrder order = new GuardedOrder();
        order.tenantId = "tenant-b";
        assertThatCode(() -> guard("").beforeUpdate(null, statement(SqlCommandType.INSERT), order))
                .doesNotThrowAnyException();

        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.getTenant().getIgnoreTables().add("guarded_order");
        TenantColumnGuardInnerInterceptor ignoring =
                new TenantColumnGuardInnerInterceptor(new ChaosTenantLineHandler(() -> "tenant-a", properties));
        assertThatCode(() -> ignoring.beforeUpdate(null, statement(SqlCommandType.INSERT), order))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldSkipStatementsMarkedToIgnoreTenantLine() {
        TenantColumnGuardInnerInterceptor guard = guard("platform");
        GuardedOrder seed = new GuardedOrder();
        seed.tenantId = "tenant-new";

        assertThatCode(() -> InterceptorIgnoreHelper.execute(IgnoreStrategy.builder().tenantLine(true).build(),
                () -> guard.beforeUpdate(null, statement(SqlCommandType.INSERT), seed)))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldNotTreatWrapperWhereEntityAsWrittenValue() {
        TenantColumnGuardInnerInterceptor guard = guard("tenant-a");
        GuardedOrder where = new GuardedOrder();
        where.tenantId = "tenant-b";
        UpdateWrapper<GuardedOrder> wrapper = new UpdateWrapper<>(where);
        wrapper.set("order_no", "N-1");

        assertThatCode(() -> guard.beforeUpdate(null, statement(SqlCommandType.UPDATE), Map.of("ew", wrapper)))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldCompareNumericTenantColumnsByValue() {
        TenantColumnGuardInnerInterceptor guard = guard("001");
        NumericTenantOrder own = new NumericTenantOrder();
        own.tenantId = 1L;
        NumericTenantOrder foreign = new NumericTenantOrder();
        foreign.tenantId = 2L;

        assertThatCode(() -> guard.beforeUpdate(null, statement(SqlCommandType.INSERT), own)).doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.beforeUpdate(null, statement(SqlCommandType.INSERT), foreign))
                .isInstanceOf(BizException.class);
    }

    private static TenantColumnGuardInnerInterceptor guard(String tenantId) {
        return new TenantColumnGuardInnerInterceptor(
                new ChaosTenantLineHandler(() -> tenantId, new ChaosMybatisProperties()));
    }

    private static MappedStatement statement(SqlCommandType type) {
        return new MappedStatement.Builder(CONFIGURATION, "test.GuardedOrderMapper." + type.name().toLowerCase(),
                new StaticSqlSource(CONFIGURATION, "select 1"), type).build();
    }

    @TableName("guarded_order")
    static class GuardedOrder {

        Long id;

        String tenantId;

        String orderNo;
    }

    @TableName("numeric_tenant_order")
    static class NumericTenantOrder {

        Long id;

        Long tenantId;
    }
}
