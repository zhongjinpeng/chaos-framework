package com.chaos.mybatis.tenant;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.update.Update;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.mybatis.support.UpdateWrapperSets;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 写入租户列的值必须等于当前租户。
 *
 * <p>MyBatis-Plus 的租户插件只给 SELECT / UPDATE / DELETE 追加 {@code WHERE tenant_id = 当前租户}：
 * INSERT 的列里已经有租户列时原样保留调用方给出的值，UPDATE 的 {@code SET tenant_id = ?} 也不做检查。
 * 实体上带 {@code tenantId} 字段、且该字段被请求参数覆盖（例如整体拷贝 DTO）时，前者会把数据写进其他租户，
 * 后者会把本租户的数据"迁移"到其他租户。</p>
 *
 * <p>本拦截器在执行前检查 MyBatis-Plus 实体参数（{@code insert}、{@code updateById}、{@code update(entity, wrapper)}，
 * 含批量写）和 {@code UpdateWrapper#set} 中的租户列取值，与当前租户不一致时抛出
 * {@link BizException}({@link CommonErrorCode#FORBIDDEN})；租户列通过 {@code setSql} 等无法识别取值的方式更新时同样拒绝。
 * 当前没有租户、表被租户插件忽略（忽略表、物理隔离路由）、Mapper 方法标注了
 * {@code @InterceptorIgnore(tenantLine = "true")} 时不检查；平台租户开通新租户、数据迁移等确需跨租户写入的语句
 * 用该注解放行，或通过 {@code chaos.mybatis.tenant.column-guard-enabled=false} 整体关闭。
 * {@code update(entity, wrapper)} 中 wrapper 自带的实体是 WHERE 条件，不做检查。
 * 租户列为数值类型时按数值比较（{@code "001"} 与 {@code 1L} 视为相同）。手写 XML 的 SQL 不在检查范围内。</p>
 *
 * @author Michael
 * @since 3.0.0
 */
public class TenantColumnGuardInnerInterceptor implements InnerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(TenantColumnGuardInnerInterceptor.class);

    private final ChaosTenantLineHandler tenantLineHandler;

    /**
     * 实体类 → 租户列字段（已 setAccessible），没有租户列时为空列表。
     */
    private final ConcurrentMap<Class<?>, List<Field>> tenantFieldCache = new ConcurrentHashMap<>();

    /**
     * 创建租户列写入校验拦截器。
     *
     * @param tenantLineHandler 与租户插件共用的处理器，提供当前租户、租户列与忽略表规则
     */
    public TenantColumnGuardInnerInterceptor(ChaosTenantLineHandler tenantLineHandler) {
        this.tenantLineHandler = Objects.requireNonNull(tenantLineHandler, "tenantLineHandler must not be null");
    }

    @Override
    public void beforeUpdate(Executor executor, MappedStatement ms, Object parameter) {
        SqlCommandType commandType = ms.getSqlCommandType();
        if (commandType != SqlCommandType.INSERT && commandType != SqlCommandType.UPDATE) {
            return;
        }
        if (InterceptorIgnoreHelper.willIgnoreTenantLine(ms.getId())) {
            return;
        }
        String tenantId = tenantLineHandler.currentTenantId();
        if (tenantId.isEmpty()) {
            return;
        }
        String tenantColumn = UpdateWrapperSets.normalizeColumn(tenantLineHandler.getTenantIdColumn());
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        inspect(ms, parameter, tenantId, tenantColumn, visited);
    }

    private void inspect(MappedStatement ms, Object parameter, String tenantId, String tenantColumn, Set<Object> visited) {
        if (parameter == null || !visited.add(parameter)) {
            return;
        }
        if (parameter instanceof AbstractWrapper<?, ?, ?> wrapper) {
            // wrapper 自带的实体是 WHERE 条件而不是写入值；写入的实体是参数 Map 中的 et。
            if (parameter instanceof Update<?, ?> update) {
                inspectWrapper(ms, wrapper, update, tenantId, tenantColumn);
            }
            return;
        }
        if (parameter instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                inspect(ms, value, tenantId, tenantColumn, visited);
            }
            return;
        }
        if (parameter instanceof Collection<?> collection) {
            for (Object item : collection) {
                inspect(ms, item, tenantId, tenantColumn, visited);
            }
            return;
        }
        if (parameter instanceof Object[] array) {
            for (Object item : array) {
                inspect(ms, item, tenantId, tenantColumn, visited);
            }
            return;
        }
        if (isScalarOrFrameworkType(parameter.getClass())) {
            return;
        }
        inspectEntity(parameter, tenantId, tenantColumn);
    }

    private void inspectEntity(Object entity, String tenantId, String tenantColumn) {
        TableInfo tableInfo = TableInfoHelper.getTableInfo(entity.getClass());
        if (tableInfo == null || tenantLineHandler.ignoreTable(tableInfo.getTableName())) {
            return;
        }
        List<Field> tenantFields = tenantFieldCache.computeIfAbsent(entity.getClass(),
                type -> tenantFields(tableInfo, tenantColumn));
        for (Field field : tenantFields) {
            Object value;
            try {
                value = field.get(entity);
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException("Cannot read tenant field " + entity.getClass().getName() + "."
                        + field.getName(), ex);
            }
            requireCurrentTenant(value, tenantId, tableInfo.getTableName());
        }
    }

    private static List<Field> tenantFields(TableInfo tableInfo, String tenantColumn) {
        List<Field> fields = new ArrayList<>(1);
        for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
            if (tenantColumn.equals(UpdateWrapperSets.normalizeColumn(fieldInfo.getColumn()))) {
                Field field = fieldInfo.getField();
                try {
                    field.setAccessible(true);
                } catch (RuntimeException ex) {
                    throw new IllegalStateException("Cannot read tenant field " + tableInfo.getEntityType().getName()
                            + "." + fieldInfo.getProperty(), ex);
                }
                fields.add(field);
            }
        }
        return List.copyOf(fields);
    }

    private void inspectWrapper(MappedStatement ms, AbstractWrapper<?, ?, ?> wrapper, Update<?, ?> update,
                                String tenantId, String tenantColumn) {
        String sqlSet = update.getSqlSet();
        if (sqlSet == null || sqlSet.isBlank()) {
            return;
        }
        TableInfo tableInfo = UpdateWrapperSets.resolveTableInfo(ms, wrapper);
        if (tableInfo != null && tenantLineHandler.ignoreTable(tableInfo.getTableName())) {
            return;
        }
        String tableName = tableInfo == null ? ms.getId() : tableInfo.getTableName();
        for (String fragment : UpdateWrapperSets.splitFragments(sqlSet)) {
            if (!tenantColumn.equals(UpdateWrapperSets.assignedColumn(fragment))) {
                continue;
            }
            String parameterName = UpdateWrapperSets.parameterName(fragment).orElse(null);
            if (parameterName == null) {
                log.warn("Rejected tenant column update with unverifiable SET fragment, statement={}", ms.getId());
                throw forbidden(tableName);
            }
            requireCurrentTenant(wrapper.getParamNameValuePairs().get(parameterName), tenantId, tableName);
        }
    }

    private static void requireCurrentTenant(Object value, String tenantId, String tableName) {
        if (value == null) {
            return;
        }
        if (!sameTenant(value, tenantId)) {
            // 不回显租户值：可能来自请求参数。
            log.warn("Rejected write of a foreign tenant id into table {}", tableName);
            throw forbidden(tableName);
        }
    }

    /**
     * 字符串按去空白后的字面值比较；数值类型的租户列按数值比较，当前租户不是数字时视为不同租户。
     */
    static boolean sameTenant(Object value, String tenantId) {
        if (value instanceof Number number) {
            try {
                return new BigDecimal(number.toString()).compareTo(new BigDecimal(tenantId)) == 0;
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        return tenantId.equals(String.valueOf(value).trim());
    }

    private static BizException forbidden(String tableName) {
        return new BizException(CommonErrorCode.FORBIDDEN,
                "tenant column of " + tableName + " must equal the current tenant");
    }

    private static boolean isScalarOrFrameworkType(Class<?> clazz) {
        if (clazz.isPrimitive() || clazz.isEnum()) {
            return true;
        }
        String name = clazz.getName();
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("jakarta.")
                || name.startsWith("org.apache.ibatis.")
                || name.startsWith("com.baomidou.mybatisplus.");
    }
}
