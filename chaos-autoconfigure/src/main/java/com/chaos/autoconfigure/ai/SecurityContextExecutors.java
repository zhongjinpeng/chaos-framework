package com.chaos.autoconfigure.ai;

import java.util.concurrent.Executor;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;

/**
 * 让助手工作线程带上发起请求时的 Spring Security 上下文，工具方法上的权限注解才能按当前用户判断。
 * 只在 Spring Security 存在时调用。
 *
 * @author Michael
 * @since 4.1.0
 */
final class SecurityContextExecutors {

    static final String SECURITY_CLASS = "org.springframework.security.core.context.SecurityContextHolder";

    private SecurityContextExecutors() {
    }

    static Executor wrap(Executor delegate) {
        return task -> delegate.execute(new DelegatingSecurityContextRunnable(task));
    }
}
