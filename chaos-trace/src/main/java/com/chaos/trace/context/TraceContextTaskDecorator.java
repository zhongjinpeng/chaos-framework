package com.chaos.trace.context;

import com.chaos.core.context.ContextPropagation;
import java.util.Objects;
import org.springframework.core.task.TaskDecorator;

/**
 * 异步线程池上下文传播装饰器。
 *
 * <p>在任务提交线程捕获所有已注册的 {@link ContextPropagation} 上下文（Trace、MDC、Request、Tenant、DataScope 等），
 * 若类路径中存在 {@code spring-security-core} 则同时捕获安全认证上下文；在工作线程执行期间恢复，并在执行结束后无损还原工作线程原有状态。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TraceContextTaskDecorator implements TaskDecorator {

    private static final boolean SECURITY_PRESENT = isSecurityPresent();

    @Override
    public Runnable decorate(Runnable runnable) {
        Objects.requireNonNull(runnable, "runnable must not be null");
        Runnable wrapped = ContextPropagation.wrap(runnable);
        return SECURITY_PRESENT ? SecurityContextPropagation.wrap(wrapped) : wrapped;
    }

    private static boolean isSecurityPresent() {
        try {
            Class.forName(
                    "org.springframework.security.core.context.SecurityContextHolder",
                    false,
                    TraceContextTaskDecorator.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }
}
