package com.chaos.security.aop;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.ClassFilter;
import org.springframework.aop.Pointcut;
import org.springframework.aop.framework.AopInfrastructureBean;
import org.springframework.aop.support.AbstractPointcutAdvisor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.Aware;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationListener;
import org.springframework.context.Lifecycle;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.function.SingletonSupplier;

/**
 * 按安全注解拦截方法的 Spring AOP Advisor。
 *
 * <p>设计目的：AspectJ 的 {@code @within(X)} 按方法的<strong>声明类</strong>匹配，继承自未加注解父类的方法
 * 不会命中，类级权限注解因此保护不到这些方法；{@code @target(X)} 又会让 Spring 为所有 Bean 创建代理。
 * 本 Advisor 的切点按<strong>运行时 Bean 类</strong>判断：</p>
 * <ul>
 *     <li>Bean 类（含父类、接口）标注了注解：拦截该 Bean 的全部业务方法（不含 {@link Object} 的方法），
 *     包括从父类继承的方法；</li>
 *     <li>方法（含接口或父类上的同签名方法）标注了注解：拦截该方法。</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * @Bean
 * Advisor permissionAdvisor(PermissionCheckService service) {
 *     return new SecurityAnnotationAdvisor(Permission.class, new PermissionAspect(service), Ordered.LOWEST_PRECEDENCE - 100);
 * }
 * }</pre>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SecurityAnnotationAdvisor extends AbstractPointcutAdvisor {

    private final transient Pointcut pointcut;

    private final transient MethodInterceptor interceptor;

    /**
     * 创建 Advisor。
     *
     * @param annotationType 触发拦截的安全注解类型
     * @param interceptor 执行判定逻辑的拦截器
     * @param order Advisor 顺序，值越小越先执行（越外层）
     */
    public SecurityAnnotationAdvisor(
            Class<? extends Annotation> annotationType,
            MethodInterceptor interceptor,
            int order) {
        this(annotationType, interceptorSupplier(interceptor), order);
    }

    /**
     * 创建延迟初始化拦截器的 Advisor。
     *
     * <p>Advisor 会在容器早期被创建；如果此时就构造拦截器，它依赖的权限服务等 Bean 会被提前初始化，
     * 从而错过其他 BeanPostProcessor（例如事务代理）。传入 Supplier 后，拦截器在第一次拦截方法时才创建。</p>
     *
     * @param annotationType 触发拦截的安全注解类型
     * @param interceptorSupplier 拦截器提供者，只会被调用一次
     * @param order Advisor 顺序，值越小越先执行（越外层）
     */
    public SecurityAnnotationAdvisor(
            Class<? extends Annotation> annotationType,
            Supplier<? extends MethodInterceptor> interceptorSupplier,
            int order) {
        Objects.requireNonNull(annotationType, "annotationType must not be null");
        Objects.requireNonNull(interceptorSupplier, "interceptorSupplier must not be null");
        SingletonSupplier<MethodInterceptor> lazy = SingletonSupplier.of(interceptorSupplier::get);
        this.interceptor = invocation -> lazy.obtain().invoke(invocation);
        this.pointcut = new SecurityAnnotationPointcut(annotationType);
        setOrder(order);
    }

    /**
     * 返回按运行时 Bean 类与方法注解匹配的切点。
     */
    @Override
    public Pointcut getPointcut() {
        return pointcut;
    }

    /**
     * 返回执行安全判定的拦截器。
     */
    @Override
    public Advice getAdvice() {
        return interceptor;
    }

    private static Supplier<MethodInterceptor> interceptorSupplier(MethodInterceptor interceptor) {
        Objects.requireNonNull(interceptor, "interceptor must not be null");
        return () -> interceptor;
    }

    private static final Set<Class<?>> LIFECYCLE_CONTRACTS = Set.of(
            InitializingBean.class,
            DisposableBean.class,
            SmartInitializingSingleton.class,
            ApplicationListener.class,
            Lifecycle.class,
            Ordered.class,
            AopInfrastructureBean.class);

    private static final class SecurityAnnotationPointcut extends StaticMethodMatcherPointcut {

        private final Class<? extends Annotation> annotationType;

        private final ClassFilter classFilter;

        private SecurityAnnotationPointcut(Class<? extends Annotation> annotationType) {
            this.annotationType = annotationType;
            this.classFilter = clazz -> AnnotationUtils.isCandidateClass(clazz, annotationType);
        }

        @Override
        public ClassFilter getClassFilter() {
            return classFilter;
        }

        @Override
        public boolean matches(Method method, Class<?> targetClass) {
            if (ReflectionUtils.isObjectMethod(method)) {
                return false;
            }
            Class<?> effectiveClass = targetClass == null ? method.getDeclaringClass() : targetClass;
            Method specificMethod = AopUtils.getMostSpecificMethod(method, effectiveClass);
            if (AnnotatedElementUtils.hasAnnotation(specificMethod, annotationType)
                    || (specificMethod != method && AnnotatedElementUtils.hasAnnotation(method, annotationType))) {
                return true;
            }
            if (isContainerLifecycleMethod(specificMethod, effectiveClass)) {
                return false;
            }
            return AnnotatedElementUtils.hasAnnotation(effectiveClass, annotationType);
        }

        /**
         * 排除 Spring 容器生命周期与 {@link Aware} 注入回调方法，
         * 防止类级安全注解在容器初始化或销毁阶段因无登录上下文拦截容器回调导致启动失败。
         */
        private static boolean isContainerLifecycleMethod(Method method, Class<?> targetClass) {
            for (Class<?> contract : LIFECYCLE_CONTRACTS) {
                if (contract.isAssignableFrom(targetClass)
                        && ClassUtils.hasMethod(contract, method.getName(), method.getParameterTypes())) {
                    return true;
                }
            }
            if (Aware.class.isAssignableFrom(targetClass)) {
                for (Class<?> iface : ClassUtils.getAllInterfacesForClassAsSet(targetClass)) {
                    if (Aware.class.isAssignableFrom(iface)
                            && ClassUtils.hasMethod(iface, method.getName(), method.getParameterTypes())) {
                        return true;
                    }
                }
            }
            return false;
        }
    }
}
