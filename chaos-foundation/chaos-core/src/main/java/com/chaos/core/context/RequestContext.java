package com.chaos.core.context;

import java.util.Optional;

/**
 * 跨 Web、RPC 与 MQ 边界传播的请求级业务上下文。
 *
 * <p>自身注册到 {@link ContextPropagation}，确保即使未引入 {@code chaos-trace}，
 * 业务侧的用户 ID、租户 ID 等请求上下文也能在异步线程池与虚拟线程间自动传播并在请求结束时兜底清理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class RequestContext {

    private static final ThreadLocal<RequestContextSnapshot> CONTEXT = new ThreadLocal<>();

    private static final ContextAccessor<RequestContextSnapshot> ACCESSOR = new ContextAccessor<>() {
        @Override
        public RequestContextSnapshot capture() {
            return CONTEXT.get();
        }

        @Override
        public Scope restore(RequestContextSnapshot snapshot) {
            RequestContextSnapshot previous = CONTEXT.get();
            if (snapshot != null) {
                CONTEXT.set(snapshot);
            } else {
                CONTEXT.remove();
            }
            return () -> {
                if (previous != null) {
                    CONTEXT.set(previous);
                } else {
                    CONTEXT.remove();
                }
            };
        }

        @Override
        public void clear() {
            CONTEXT.remove();
        }
    };

    static {
        ContextPropagation.register(ACCESSOR);
    }

    private RequestContext() {
    }

    /**
     * 设置当前线程请求上下文快照。
     *
     * @param snapshot 请求上下文快照
     */
    public static void set(RequestContextSnapshot snapshot) {
        CONTEXT.set(snapshot);
    }

    /**
     * 更新当前线程用户 ID，并保留已有 trace、span、租户和应用信息。
     *
     * @param userId 用户 ID
     */
    public static void setUserId(String userId) {
        RequestContextSnapshot snapshot = current().orElseGet(RequestContextSnapshot::empty);
        CONTEXT.set(snapshot.withUserId(userId));
    }

    /**
     * 更新当前线程租户 ID，并保留已有 trace、span、用户和应用信息。
     *
     * @param tenantId 租户 ID
     */
    public static void setTenantId(String tenantId) {
        RequestContextSnapshot snapshot = current().orElseGet(RequestContextSnapshot::empty);
        CONTEXT.set(snapshot.withTenantId(tenantId));
    }

    /**
     * 更新当前线程灰度标签，并保留其余请求上下文信息。
     *
     * @param grayTag 灰度标签
     */
    public static void setGrayTag(String grayTag) {
        RequestContextSnapshot snapshot = current().orElseGet(RequestContextSnapshot::empty);
        CONTEXT.set(snapshot.withGrayTag(grayTag));
    }

    /**
     * 获取当前线程请求上下文。
     */
    public static Optional<RequestContextSnapshot> current() {
        return Optional.ofNullable(CONTEXT.get());
    }

    /**
     * 获取当前租户 ID；不存在时返回空字符串。
     */
    public static String tenantId() {
        return current().map(RequestContextSnapshot::tenantId).orElse("");
    }

    /**
     * 获取当前用户 ID；不存在时返回空字符串。
     */
    public static String userId() {
        return current().map(RequestContextSnapshot::userId).orElse("");
    }

    /**
     * 获取当前灰度流量标签；不存在时返回空字符串。
     */
    public static String grayTag() {
        return current().map(RequestContextSnapshot::grayTag).orElse("");
    }

    /**
     * 获取当前应用名称；不存在时返回空字符串。
     */
    public static String appName() {
        return current().map(RequestContextSnapshot::appName).orElse("");
    }

    /**
     * 清理当前线程请求上下文，避免线程复用导致上下文串扰。
     */
    public static void clear() {
        CONTEXT.remove();
    }
}
