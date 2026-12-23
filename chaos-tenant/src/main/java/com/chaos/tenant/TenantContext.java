package com.chaos.tenant;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 当前线程租户上下文。
 *
 * <p>该上下文保存租户治理结果，供业务侧、MyBatis 和日志审计读取。租户 ID 仍以 `RequestContext`
 * 为主，避免出现两个租户 ID 来源。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class TenantContext {

    private static final ThreadLocal<TenantDescriptor> CONTEXT = new ThreadLocal<>();

    private static final ContextAccessor<TenantDescriptor> ACCESSOR = new ContextAccessor<>() {
        @Override
        public TenantDescriptor capture() {
            return CONTEXT.get();
        }

        @Override
        public Scope restore(TenantDescriptor snapshot) {
            TenantDescriptor previous = CONTEXT.get();
            String previousRequestTenantId = RequestContext.tenantId();
            if (snapshot != null) {
                CONTEXT.set(snapshot);
                if (!snapshot.tenantId().isBlank()) {
                    RequestContext.setTenantId(snapshot.tenantId());
                }
            } else {
                CONTEXT.remove();
            }
            return () -> {
                if (previous != null) {
                    CONTEXT.set(previous);
                } else {
                    CONTEXT.remove();
                }
                RequestContext.setTenantId(previousRequestTenantId);
            };
        }

        /**
         * 请求边界兜底清理。
         *
         * <p>业务代码 {@code TenantContext.set} 后如果忘记清理，Tomcat 线程复用时下一个请求会读到上一个租户，
         * MyBatis 租户插件又优先读取该值，会造成数据串租户。Web 层 TraceFilter 在请求结束时通过
         * {@code ContextPropagation.clearAll()} 调用这里。</p>
         */
        @Override
        public void clear() {
            CONTEXT.remove();
        }
    };

    static {
        ContextPropagation.register(ACCESSOR);
    }

    private TenantContext() {
    }

    /**
     * 设置当前线程租户描述，并同步租户 ID 到请求上下文。
     */
    public static void set(TenantDescriptor descriptor) {
        if (descriptor == null) {
            clear();
            return;
        }
        CONTEXT.set(descriptor);
        if (!descriptor.tenantId().isBlank()) {
            RequestContext.setTenantId(descriptor.tenantId());
        }
    }

    /**
     * 获取当前线程租户描述。
     */
    public static Optional<TenantDescriptor> current() {
        return Optional.ofNullable(CONTEXT.get());
    }

    /**
     * 获取当前租户 ID。
     */
    public static String tenantId() {
        return current().map(TenantDescriptor::tenantId).orElseGet(RequestContext::tenantId);
    }

    /**
     * 获取当前租户状态。
     */
    public static TenantStatus status() {
        return current().map(TenantDescriptor::status).orElse(TenantStatus.UNKNOWN);
    }

    /**
     * 在指定租户的上下文中执行，结束后恢复原来的租户，异常时同样恢复。
     *
     * <p>用于平台任务、匿名接口等需要临时进入某个租户的场景。这里只切换上下文，不校验租户状态与调用方权限。</p>
     *
     * @param tenantId 目标租户 ID，不能为空
     * @param action 执行逻辑
     * @param <T> 返回值类型
     * @return 执行结果
     * @since 4.4.0
     */
    public static <T> T callAs(String tenantId, Supplier<T> action) {
        Objects.requireNonNull(action, "action must not be null");
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        try (ContextAccessor.Scope ignored = ACCESSOR.restore(TenantDescriptor.active(tenantId))) {
            return action.get();
        }
    }

    /**
     * 在指定租户的上下文中执行，无返回值，见 {@link #callAs(String, Supplier)}。
     *
     * @param tenantId 目标租户 ID，不能为空
     * @param action 执行逻辑
     * @since 4.4.0
     */
    public static void runAs(String tenantId, Runnable action) {
        Objects.requireNonNull(action, "action must not be null");
        callAs(tenantId, () -> {
            action.run();
            return null;
        });
    }

    /**
     * 清理当前线程租户上下文。
     */
    public static void clear() {
        CONTEXT.remove();
    }
}
