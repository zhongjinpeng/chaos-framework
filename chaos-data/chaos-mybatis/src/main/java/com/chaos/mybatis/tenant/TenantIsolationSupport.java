package com.chaos.mybatis.tenant;

import com.chaos.tenant.TenantContext;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import java.util.Optional;

/**
 * 租户隔离模式运行时读取辅助工具。
 *
 * <p>封装对 {@code chaos-tenant} {@link TenantContext} 的可选访问：若运行期类路径排除了 {@code chaos-tenant}，
 * 自动退化为空结果而不会触发类加载异常。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class TenantIsolationSupport {

    private static final boolean TENANT_CONTEXT_PRESENT = detectTenantContext();

    private TenantIsolationSupport() {
    }

    /**
     * 读取当前线程激活的租户隔离上下文。
     *
     * @return 当前租户标识与隔离模式；未设置或类路径不含租户模块时返回 {@link Optional#empty()}
     */
    public static Optional<ResolvedTenantIsolation> current() {
        if (!TENANT_CONTEXT_PRESENT) {
            return Optional.empty();
        }
        return TenantContextAccessor.read();
    }

    /**
     * 判断当前线程是否处于物理隔离模式（独立数据库 {@code DATABASE} 或独立 {@code SCHEMA}）。
     *
     * @return 处于物理库或独立 Schema 隔离模式时返回 {@code true}
     */
    public static boolean isPhysicalIsolationActive() {
        return current()
                .map(resolved -> resolved.kind() == IsolationKind.DATABASE || resolved.kind() == IsolationKind.SCHEMA)
                .orElse(false);
    }

    private static boolean detectTenantContext() {
        try {
            Class.forName("com.chaos.tenant.TenantContext", false, TenantIsolationSupport.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    /**
     * 数据层租户隔离形态。
     */
    public enum IsolationKind {
        /** 共享库共享表（通过 {@code tenant_id} 列过滤）。 */
        SHARED_SCHEMA,
        /** 共享库独立 Schema。 */
        SCHEMA,
        /** 独立数据库。 */
        DATABASE
    }

    /**
     * 当前解析出的租户与隔离形态。
     *
     * @param tenantId 租户标识
     * @param kind 隔离形态
     */
    public record ResolvedTenantIsolation(String tenantId, IsolationKind kind) {
    }

    private static final class TenantContextAccessor {

        private TenantContextAccessor() {
        }

        private static Optional<ResolvedTenantIsolation> read() {
            Optional<TenantDescriptor> descriptorOpt = TenantContext.current();
            if (descriptorOpt.isEmpty()) {
                return Optional.empty();
            }
            TenantDescriptor descriptor = descriptorOpt.get();
            String tenantId = descriptor.tenantId() == null ? "" : descriptor.tenantId().trim();
            TenantIsolationMode mode = descriptor.isolationMode();
            IsolationKind kind = switch (mode) {
                case DATABASE -> IsolationKind.DATABASE;
                case SCHEMA -> IsolationKind.SCHEMA;
                case SHARED_SCHEMA -> IsolationKind.SHARED_SCHEMA;
            };
            return Optional.of(new ResolvedTenantIsolation(tenantId, kind));
        }
    }
}
