package com.chaos.security.permission;

import com.chaos.security.annotation.Permission;
import com.chaos.security.auth.SecurityUtils;
import com.chaos.audit.AuditAction;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.security.aop.SecuredInvocation;
import com.chaos.security.aop.SecurityAnnotationAdvisor;
import com.chaos.security.aop.SecurityAnnotations;
import java.lang.reflect.Method;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;

/**
 * 基于 {@link Permission} 注解的方法权限切面。
 *
 * <p>判定规则：方法级注解优先，其次是运行时目标类（含父类、接口）上的类级注解；权限不足时发布
 * {@code security.permission.denied} 审计事件并抛出 {@link PermissionDeniedException}。</p>
 *
 * <p>注册方式：框架自动装配通过 {@link SecurityAnnotationAdvisor} 注册（覆盖继承方法与 JDK 代理）；
 * 也可以作为 {@code @Aspect} Bean 注册，但 {@code @within} 匹配不到继承自未加注解父类的方法。</p>
 *
 * <p>fail-closed：{@code @Permission} 的值为空属于配置错误，直接拒绝访问而不是放行。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Aspect
public class PermissionAspect implements MethodInterceptor {

    private final PermissionCheckService permissionCheckService;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosMetrics metrics;

    /**
     * 创建权限切面。
     */
    public PermissionAspect(PermissionCheckService permissionCheckService, AuditEventPublisher auditEventPublisher) {
        this.permissionCheckService = permissionCheckService;
        this.auditEventPublisher = auditEventPublisher;
        this.metrics = NoopChaosMetrics.instance();
    }

    public PermissionAspect(PermissionCheckService permissionCheckService) {
        this(permissionCheckService, null);
    }

    /**
     * 创建权限切面并上报治理指标。
     */
    public PermissionAspect(
            PermissionCheckService permissionCheckService,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics) {
        this.permissionCheckService = permissionCheckService;
        this.auditEventPublisher = auditEventPublisher;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * AspectJ 注册方式的入口：执行业务方法前校验权限编码。
     *
     * @param joinPoint 连接点
     * @return 业务方法返回值
     * @throws Throwable 权限不足时抛出 {@link PermissionDeniedException}，其余异常原样传播
     */
    @Around("@within(com.chaos.security.annotation.Permission) || @annotation(com.chaos.security.annotation.Permission)")
    public Object checkPermission(ProceedingJoinPoint joinPoint) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = SecurityAnnotations.targetClass(joinPoint.getTarget(), signature.getDeclaringType());
        return check(signature.getMethod(), targetClass, joinPoint::proceed);
    }

    /**
     * Advisor 注册方式的入口。
     *
     * @param invocation 方法调用
     * @return 业务方法返回值
     * @throws Throwable 同 {@link #checkPermission(ProceedingJoinPoint)}
     */
    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Class<?> targetClass = SecurityAnnotations.targetClass(invocation.getThis(), invocation.getMethod().getDeclaringClass());
        return check(invocation.getMethod(), targetClass, invocation::proceed);
    }

    private Object check(Method method, Class<?> targetClass, SecuredInvocation invocation) throws Throwable {
        Permission permission = SecurityAnnotations.resolve(method, targetClass, Permission.class);
        if (permission == null) {
            // 切点命中但解析不到注解只可能来自自定义切点配置错误：拒绝而不是放行。
            denied("");
            throw new PermissionDeniedException();
        }
        String required = permission.value().trim();
        if (required.isEmpty() || !permissionCheckService.hasPermission(SecurityUtils.currentUser(), required)) {
            denied(required);
            throw new PermissionDeniedException();
        }
        return invocation.proceed();
    }

    private void denied(String permission) {
        metrics.increment(ChaosMeterNames.SECURITY_ACCESS_DENIED, ChaosMeterNames.TAG_SOURCE, "permission");
        if (auditEventPublisher != null) {
            auditEventPublisher.publish(AuditSupport.event(
                            AuditAction.SECURITY_PERMISSION_DENIED,
                            AuditOutcome.DENIED)
                    .principalId(SecurityUtils.currentUser().map(user -> user.userId()).orElse(""))
                    .tenantId(SecurityUtils.currentUser().map(user -> user.tenantId()).orElse(""))
                    .reason(permission.isEmpty() ? "permission is not configured" : "permission denied")
                    .attributes(AuditSupport.attributes("permission", permission))
                    .build());
        }
    }
}
