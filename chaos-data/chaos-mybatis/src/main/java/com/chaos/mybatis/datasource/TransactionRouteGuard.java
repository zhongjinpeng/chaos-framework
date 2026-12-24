package com.chaos.mybatis.datasource;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.util.List;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务内数据源路由一致性守卫。
 *
 * <p>Spring 事务在开启时就取得并绑定了连接，事务中途再切换租户（例如 {@code TenantContext.runAs}）不会重新取连接。
 * 物理隔离模式下，多租户 SQL 改写按“当前线程的租户”判断连接已落在租户独立库并省略 {@code tenant_id} 条件；
 * 若此时连接其实属于事务开启时的另一个路由，就会在别的租户库（或共享库）上执行不带租户条件的 SQL。</p>
 *
 * <p>守卫在事务内第一次执行多租户 SQL 时把当时的路由键记到事务资源上，之后同一事务内再出现不同的租户物理路由时
 * 直接拒绝执行。挂起的外层事务（{@code REQUIRES_NEW}）各自独立记录。</p>
 *
 * <p>局限：路由键取自事务内第一条多租户 SQL 执行时的上下文，而不是连接真正取得时；
 * “开启事务后、执行任何 SQL 之前就切换租户”的写法检测不到，仍应把租户切换放在事务边界之外。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class TransactionRouteGuard {

    private static final Object RESOURCE_KEY = new Object();

    private TransactionRouteGuard() {
    }

    /**
     * 记录并返回当前事务绑定的路由键。
     *
     * @param currentRouteKey 按当前线程上下文解析出的路由键，走默认主库时传空字符串
     * @return 当前事务已记录的路由键；没有活动事务时原样返回 {@code currentRouteKey}
     */
    public static String bindIfAbsent(String currentRouteKey) {
        String routeKey = currentRouteKey == null ? "" : currentRouteKey;
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return routeKey;
        }
        Object bound = TransactionSynchronizationManager.getResource(RESOURCE_KEY);
        if (bound instanceof String boundKey) {
            return boundKey;
        }
        TransactionSynchronizationManager.bindResource(RESOURCE_KEY, routeKey);
        TransactionSynchronizationManager.registerSynchronization(new RouteKeySynchronization(routeKey));
        return routeKey;
    }

    /**
     * 校验当前租户物理路由与事务已绑定的路由一致，不一致时拒绝执行 SQL。
     *
     * @param tenantRouteKey 当前线程租户对应的物理路由键
     * @throws ChaosDiagnosticException 事务连接属于另一个路由时抛出
     */
    public static void requireSameRoute(String tenantRouteKey) {
        String bound = bindIfAbsent(tenantRouteKey);
        if (!bound.equals(tenantRouteKey)) {
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "Tenant route changed inside a transaction：事务内切换了租户物理路由，拒绝执行 SQL",
                    List.of("事务开启时已取得连接（路由 " + describe(bound) + "），事务中途切换租户不会重新取连接",
                            "当前线程租户对应的物理路由是 " + describe(tenantRouteKey)
                                    + "，继续执行会在另一个库上省略 tenant_id 条件"),
                    List.of("把 TenantContext.runAs(...) 放到事务边界之外，或让被调用方法使用 REQUIRES_NEW 开启新事务",
                            "跨租户批处理按租户分别开启事务")));
        }
    }

    private static String describe(String routeKey) {
        return routeKey.isEmpty() ? "<默认主库>" : routeKey;
    }

    private static final class RouteKeySynchronization implements TransactionSynchronization {

        private final String routeKey;

        private RouteKeySynchronization(String routeKey) {
            this.routeKey = routeKey;
        }

        @Override
        public void suspend() {
            TransactionSynchronizationManager.unbindResourceIfPossible(RESOURCE_KEY);
        }

        @Override
        public void resume() {
            TransactionSynchronizationManager.unbindResourceIfPossible(RESOURCE_KEY);
            TransactionSynchronizationManager.bindResource(RESOURCE_KEY, routeKey);
        }

        @Override
        public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(RESOURCE_KEY);
        }
    }
}
