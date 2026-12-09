package com.chaos.web.reactive.filter;

import io.micrometer.context.ContextRegistry;
import reactor.core.publisher.Hooks;

/**
 * 安装 Reactor 自动上下文传播下的 MDC 桥接。
 *
 * <p>只能在类路径存在 {@code io.micrometer:context-propagation} 时调用（Spring Boot Actuator / Micrometer
 * Observation 会传递引入）。自动配置据此注册 {@link ReactiveMdcThreadLocalAccessor}，并在应用未显式设置
 * {@code spring.reactor.context-propagation} 时开启 {@link Hooks#enableAutomaticContextPropagation()}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveMdcContextPropagation {

    private ReactiveMdcContextPropagation() {
    }

    /**
     * 向全局 {@link ContextRegistry} 注册 MDC 访问器；同 key 重复注册会替换旧实例。
     */
    public static void registerAccessor() {
        ContextRegistry.getInstance().registerThreadLocalAccessor(new ReactiveMdcThreadLocalAccessor());
    }

    /**
     * 注册 MDC 访问器并开启 Reactor 自动上下文传播。
     */
    public static void install() {
        registerAccessor();
        Hooks.enableAutomaticContextPropagation();
    }
}
