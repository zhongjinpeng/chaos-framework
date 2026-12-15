package com.chaos.security.aop;

/**
 * 被安全注解保护的方法调用。
 *
 * <p>统一 AspectJ {@code ProceedingJoinPoint#proceed()} 与 AOP Alliance {@code MethodInvocation#proceed()}，
 * 使权限、授权、数据权限切面的判定逻辑只写一份，同时支持 {@code @Aspect} 注册方式与
 * {@link SecurityAnnotationAdvisor} 注册方式。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface SecuredInvocation {

    /**
     * 继续执行被保护的方法。
     *
     * @return 方法返回值
     * @throws Throwable 方法抛出的任何异常原样传播
     */
    Object proceed() throws Throwable;
}
