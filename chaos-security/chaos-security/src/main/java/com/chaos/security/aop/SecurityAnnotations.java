package com.chaos.security.aop;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;

/**
 * 安全注解解析工具：方法级注解优先，其次是<strong>运行时目标类</strong>上的类级注解。
 *
 * <p>为什么按运行时目标类解析：类级注解标在 {@code OrderController} 上、而方法继承自未加注解的
 * {@code BaseCrudController} 时，方法的声明类是基类；如果按声明类查找就找不到注解，权限检查会被跳过。
 * 同理，JDK 动态代理下拿到的是接口方法，需要先换成实现类上最具体的方法再查找方法级注解。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SecurityAnnotations {

    private SecurityAnnotations() {
    }

    /**
     * 解析生效的安全注解。
     *
     * @param method 被调用的方法（可能是接口方法或父类方法）
     * @param targetClass 运行时目标类；为 {@code null} 时退回方法声明类
     * @param annotationType 注解类型
     * @param <A> 注解类型
     * @return 方法级或类级注解；都没有时返回 {@code null}
     */
    public static <A extends Annotation> A resolve(Method method, Class<?> targetClass, Class<A> annotationType) {
        Class<?> effectiveClass = targetClass == null ? method.getDeclaringClass() : targetClass;
        Method specificMethod = AopUtils.getMostSpecificMethod(method, effectiveClass);
        A methodAnnotation = AnnotatedElementUtils.findMergedAnnotation(specificMethod, annotationType);
        if (methodAnnotation == null && specificMethod != method) {
            methodAnnotation = AnnotatedElementUtils.findMergedAnnotation(method, annotationType);
        }
        if (methodAnnotation != null) {
            return methodAnnotation;
        }
        return AnnotatedElementUtils.findMergedAnnotation(effectiveClass, annotationType);
    }

    /**
     * 返回对象的运行时用户类（剥离 CGLIB 代理）；对象为 {@code null} 时返回 {@code fallback}。
     *
     * @param target 目标对象，可为 {@code null}
     * @param fallback 目标为空时使用的类
     * @return 运行时目标类
     */
    public static Class<?> targetClass(Object target, Class<?> fallback) {
        return target == null ? fallback : AopUtils.getTargetClass(target);
    }
}
