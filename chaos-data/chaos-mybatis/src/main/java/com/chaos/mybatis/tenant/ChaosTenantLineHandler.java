package com.chaos.mybatis.tenant;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.datasource.DataSourceContextHolder;
import com.chaos.mybatis.datasource.TenantRouteResolver;
import com.chaos.mybatis.datasource.TransactionRouteGuard;
import com.chaos.mybatis.sql.SqlLiterals;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.Expression;

/**
 * 多租户 SQL 改写处理器。
 *
 * <p>租户 ID 最终会拼进 SQL 字面量，这里做两层防护：</p>
 * <ol>
 *     <li>按 {@code chaos.mybatis.tenant.id-pattern} 白名单校验，不合法直接拒绝执行 SQL；</li>
 *     <li>通过 {@link SqlLiterals} 按方言转义，即使放宽白名单也不会产生注入。</li>
 * </ol>
 *
 * <p>当当前租户处于物理库（{@code DATABASE}）或独立 Schema（{@code SCHEMA}）隔离模式、且本次 SQL 确实走租户路由时，
 * {@link #ignoreTable(String)} 自动返回 {@code true}，避免在无 {@code tenant_id} 列的独立库/Schema 表上重复拼接行级过滤条件。
 * "确实走租户路由"要求同时满足：开启了 {@code chaos.mybatis.tenant.routing-enabled}（否则连接一定落在共享主库）、
 * 动态数据源使用的 {@link TenantRouteResolver} 为当前线程解析出非空路由键，并且线程上没有与之不同的显式数据源路由
 * （{@code @DataSourceRoute} / {@link DataSourceContextHolder}，动态数据源会优先走显式路由，通常是共享库）。
 * 任一条件不满足都保留 {@code tenant_id} 条件，防止跨租户读写。事务内中途切换到另一个租户物理路由时，
 * {@link TransactionRouteGuard} 会拒绝执行 SQL（连接仍属于事务开启时的路由）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosTenantLineHandler implements TenantLineHandler {

    private final TenantIdProvider tenantIdProvider;

    private final ChaosMybatisProperties properties;

    private final DbType effectiveDbType;

    private final Pattern tenantIdPattern;

    private final TenantRouteResolver tenantRouteResolver;

    /**
     * 创建多租户 SQL 改写处理器。
     */
    public ChaosTenantLineHandler(TenantIdProvider tenantIdProvider, ChaosMybatisProperties properties) {
        this(tenantIdProvider, properties, null);
    }

    /**
     * 创建多租户 SQL 改写处理器并指定自动识别后的有效数据库方言。
     */
    public ChaosTenantLineHandler(
            TenantIdProvider tenantIdProvider, ChaosMybatisProperties properties, DbType effectiveDbType) {
        this(tenantIdProvider, properties, effectiveDbType, null);
    }

    /**
     * 创建多租户 SQL 改写处理器，并指定动态数据源实际使用的租户路由键解析器。
     *
     * @param tenantIdProvider 当前租户提供者
     * @param properties MyBatis 配置
     * @param effectiveDbType 自动识别后的有效数据库方言，可为 {@code null}
     * @param tenantRouteResolver 与 {@code ChaosDynamicRoutingDataSource} 相同的路由键解析器，
     *                            为 {@code null} 时使用 {@link TenantRouteResolver#defaultResolver()}
     */
    public ChaosTenantLineHandler(
            TenantIdProvider tenantIdProvider,
            ChaosMybatisProperties properties,
            DbType effectiveDbType,
            TenantRouteResolver tenantRouteResolver) {
        this.tenantRouteResolver = tenantRouteResolver == null ? TenantRouteResolver.defaultResolver() : tenantRouteResolver;
        this.tenantIdProvider = Objects.requireNonNull(tenantIdProvider, "tenantIdProvider must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.effectiveDbType = effectiveDbType;
        this.tenantIdPattern = Pattern.compile(properties.getTenant().getIdPattern());
    }

    /**
     * 返回当前租户 ID 字面量。
     *
     * @throws IllegalStateException 缺失租户且策略为 DENY，或租户 ID 不符合白名单
     */
    @Override
    public Expression getTenantId() {
        String tenantId = currentTenantId();
        if (tenantId.isEmpty()) {
            if (properties.getTenant().getMissingTenantBehavior() == ChaosMybatisProperties.MissingTenantBehavior.DENY) {
                throw new ChaosDiagnosticException(new ChaosDiagnostic(
                        "Missing tenant id for MyBatis tenant SQL rewrite：当前线程没有租户上下文，拒绝执行多租户 SQL",
                        List.of("chaos.mybatis.tenant.missing-tenant-behavior=DENY（默认）时，缺少租户的 SQL 不会被放行，避免全表读写",
                                "常见来源：请求未经过认证、定时任务/MQ 消费线程没有建立租户上下文、异步线程未传播上下文"),
                        List.of("Web 请求：确认 token 中带有租户 claim，或通过网关/可信代理传入租户",
                                "任务与消息：使用 DistributedJobRunner、ContextRestoringMessageConsumer，或用 RequestContext 显式设置租户",
                                "确实不需要租户隔离的表：加入 chaos.mybatis.tenant.ignore-tables 或 ignore-table-prefixes")));
            }
            return SqlLiterals.stringValue("", resolveDbType());
        }
        if (!tenantIdPattern.matcher(tenantId).matches()) {
            // 不回显租户值本身：非法值可能就是注入载荷，写进日志同样有风险。
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "Illegal tenant id for MyBatis tenant SQL rewrite：租户 ID 格式非法（长度 " + tenantId.length() + "），拒绝执行 SQL",
                    "租户 ID 不匹配 chaos.mybatis.tenant.id-pattern=" + tenantIdPattern.pattern(),
                    "检查租户来源（token claim、网关透传）是否被篡改；业务确实使用其他格式时调整 chaos.mybatis.tenant.id-pattern，"
                            + "并同步 chaos-core 的租户 ID 白名单"));
        }
        return SqlLiterals.stringValue(tenantId, resolveDbType());
    }

    private DbType resolveDbType() {
        return effectiveDbType == null ? properties.getDbType() : effectiveDbType;
    }

    @Override
    public String getTenantIdColumn() {
        return properties.getTenant().getColumn();
    }

    /**
     * 判断指定表是否跳过多租户 {@code tenant_id} SQL 改写：
     * 物理隔离模式（{@code DATABASE}/{@code SCHEMA}）且连接确实走租户自己的路由、缺失租户且策略为 {@code IGNORE}、
     * 或规范化表名命中忽略列表/前缀时均返回 {@code true}。
     */
    @Override
    public boolean ignoreTable(String tableName) {
        if (routedToTenantPhysicalStore()) {
            return true;
        }
        ChaosMybatisProperties.Tenant tenant = properties.getTenant();
        if (currentTenantId().isEmpty()
                && tenant.getMissingTenantBehavior() == ChaosMybatisProperties.MissingTenantBehavior.IGNORE) {
            return true;
        }
        String normalized = normalizeTableName(tableName).toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return true;
        }
        return tenant.getIgnoreTables().stream()
                        .anyMatch(t -> t != null && normalized.equals(normalizeTableName(t).toLowerCase(Locale.ROOT)))
                || tenant.getIgnoreTablePrefixes().stream()
                        .anyMatch(p -> p != null && !p.isBlank()
                                && normalized.startsWith(p.trim().toLowerCase(Locale.ROOT)));
    }

    /**
     * 本次 SQL 的连接是否落在当前租户自己的独立库 / Schema 上。
     *
     * <p>未开启 {@code routing-enabled} 时没有动态路由数据源，连接一定来自共享主库；路由键为空（例如隔离模式是
     * {@code DATABASE} 但租户 ID 为空）时动态数据源回落到主库；显式路由键存在且不是当前租户自身的路由键时，
     * 动态数据源优先走显式路由（见 {@code ChaosDynamicRoutingDataSource}）。这些情况都不能跳过行级租户条件。</p>
     */
    private boolean routedToTenantPhysicalStore() {
        if (!properties.getTenant().isRoutingEnabled() || !TenantIsolationSupport.isPhysicalIsolationActive()) {
            return false;
        }
        Optional<String> tenantRoute = tenantRouteResolver.resolveRouteKey().filter(key -> !key.isBlank());
        Optional<String> explicit = DataSourceContextHolder.peek();
        // 事务开启时连接已经取定：把事务内第一条多租户 SQL 的路由记下来，后面不允许再切到另一个租户物理库。
        String effectiveRoute = explicit.or(() -> tenantRoute).orElse("");
        TransactionRouteGuard.bindIfAbsent(effectiveRoute);
        if (tenantRoute.isEmpty()) {
            return false;
        }
        if (explicit.isPresent() && !explicit.equals(tenantRoute)) {
            return false;
        }
        TransactionRouteGuard.requireSameRoute(tenantRoute.get());
        return true;
    }

    static String normalizeTableName(String rawName) {
        if (rawName == null) {
            return "";
        }
        String cleaned = rawName.trim();
        int dotIndex = cleaned.lastIndexOf('.');
        if (dotIndex >= 0 && dotIndex < cleaned.length() - 1) {
            cleaned = cleaned.substring(dotIndex + 1);
        }
        return cleaned.replace("`", "").replace("\"", "").trim();
    }

    /**
     * 当前租户 ID（去除首尾空白），没有租户时返回空串。
     */
    String currentTenantId() {
        String tenantId = tenantIdProvider.currentTenantId();
        return tenantId == null ? "" : tenantId.trim();
    }
}
