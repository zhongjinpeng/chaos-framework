package com.chaos.mybatis.datasource;

import java.lang.reflect.Method;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.ClassFilter;
import org.springframework.aop.Pointcut;
import org.springframework.aop.support.AbstractPointcutAdvisor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.ReflectionUtils;

/**
 * 拦截 {@link DataSourceRoute} 注解并自动压栈/弹栈路由键的 Spring AOP Advisor。
 *
 * <p>默认顺序为 {@code Ordered.HIGHEST_PRECEDENCE + 100}，保证在 {@code @Transactional}
 * 开启数据库连接之前完成数据源路由键切换。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DataSourceRouteAdvisor extends AbstractPointcutAdvisor {

    public static final int DEFAULT_ORDER = Ordered.HIGHEST_PRECEDENCE + 100;

    private final transient Pointcut pointcut = new StaticMethodMatcherPointcut() {
        private final ClassFilter classFilter = clazz -> AnnotationUtils.isCandidateClass(clazz, DataSourceRoute.class);

        @Override
        public ClassFilter getClassFilter() {
            return classFilter;
        }

        @Override
        public boolean matches(Method method, Class<?> targetClass) {
            if (ReflectionUtils.isObjectMethod(method)) {
                return false;
            }
            return resolveRoute(method, targetClass) != null;
        }
    };

    private final transient MethodInterceptor advice = invocation -> {
        Class<?> targetClass = invocation.getThis() == null
                ? invocation.getMethod().getDeclaringClass()
                : AopUtils.getTargetClass(invocation.getThis());
        DataSourceRoute route = resolveRoute(invocation.getMethod(), targetClass);
        if (route == null || route.value().isBlank()) {
            return invocation.proceed();
        }
        try (DataSourceContextHolder.RouteScope ignored = DataSourceContextHolder.push(route.value())) {
            return invocation.proceed();
        }
    };

    /**
     * 使用默认高优先级顺序构造多数据源路由 Advisor。
     */
    public DataSourceRouteAdvisor() {
        setOrder(DEFAULT_ORDER);
    }

    @Override
    public Pointcut getPointcut() {
        return pointcut;
    }

    @Override
    public Advice getAdvice() {
        return advice;
    }

    private static DataSourceRoute resolveRoute(Method method, Class<?> targetClass) {
        Class<?> effectiveClass = targetClass == null ? method.getDeclaringClass() : targetClass;
        Method specificMethod = AopUtils.getMostSpecificMethod(method, effectiveClass);
        DataSourceRoute onMethod = AnnotatedElementUtils.findMergedAnnotation(specificMethod, DataSourceRoute.class);
        if (onMethod != null) {
            return onMethod;
        }
        return AnnotatedElementUtils.findMergedAnnotation(effectiveClass, DataSourceRoute.class);
    }
}
