package com.chaos.security.permission;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.security.access.AccessSubjectFactory;
import com.chaos.security.annotation.DataScope;
import com.chaos.security.aop.SecuredInvocation;
import com.chaos.security.aop.SecurityAnnotations;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.api.access.AuthorizationDecision;
import com.chaos.security.api.datascope.DataScopeAuthorizationService;
import com.chaos.security.api.datascope.DataScopeContext;
import com.chaos.security.api.datascope.DataScopeRequest;
import com.chaos.security.auth.SecurityUtils;
import java.lang.reflect.Method;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 基于 {@link DataScope} 注解的数据权限上下文切面。
 *
 * <p>在方法执行期间通过 {@link AccessSubjectFactory} 解析当前用户的部门等扩展主体属性，
 * 将数据权限策略编码与完整访问主体压入 {@link DataScopeContext}，由持久层（chaos-mybatis）改写 SQL。
 * 当策略编码配置为空或被显式数据权限策略拒绝时按 fail-closed 抛出 {@link PermissionDeniedException}，
 * 并上报 {@link ChaosMeterNames#SECURITY_ACCESS_DENIED}（{@code source="data-scope"}）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Aspect
public class DataScopeAspect implements MethodInterceptor {

    private final Supplier<AccessSubjectFactory> subjectFactorySupplier;

    private final Supplier<DataScopeAuthorizationService> authorizationServiceSupplier;

    private final ChaosMetrics metrics;

    /**
     * 创建默认无额外依赖的数据权限切面（兼容既有无参调用）。
     */
    public DataScopeAspect() {
        this((Supplier<AccessSubjectFactory>) null, null, null);
    }

    /**
     * 创建支持主体属性解析与拒绝指标上报的数据权限切面。
     *
     * @param subjectFactorySupplier 访问主体工厂提供器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     */
    public DataScopeAspect(Supplier<AccessSubjectFactory> subjectFactorySupplier, ChaosMetrics metrics) {
        this(subjectFactorySupplier, null, metrics);
    }

    /**
     * 创建基于 Spring {@link ObjectProvider} 延迟解析主体工厂的数据权限切面。
     *
     * @param subjectFactoryProvider 访问主体工厂延迟提供器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     */
    public DataScopeAspect(ObjectProvider<AccessSubjectFactory> subjectFactoryProvider, ChaosMetrics metrics) {
        this(subjectFactoryProvider == null ? null : subjectFactoryProvider::getIfAvailable, null, metrics);
    }

    /**
     * 创建支持主体属性解析、显式数据权限策略拦截与治理指标的数据权限切面。
     *
     * @param subjectFactorySupplier 访问主体工厂提供器，可为 {@code null}
     * @param authorizationServiceSupplier 数据权限授权服务提供器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     */
    public DataScopeAspect(
            Supplier<AccessSubjectFactory> subjectFactorySupplier,
            Supplier<DataScopeAuthorizationService> authorizationServiceSupplier,
            ChaosMetrics metrics) {
        this.subjectFactorySupplier = subjectFactorySupplier;
        this.authorizationServiceSupplier = authorizationServiceSupplier;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * AspectJ 注册方式的入口：执行业务方法期间设置数据权限策略编码。
     *
     * @param joinPoint 连接点
     * @return 业务方法返回值
     * @throws Throwable 业务方法异常原样传播
     */
    @Around("@within(com.chaos.security.annotation.DataScope) || @annotation(com.chaos.security.annotation.DataScope)")
    public Object applyDataScope(ProceedingJoinPoint joinPoint) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = SecurityAnnotations.targetClass(joinPoint.getTarget(), signature.getDeclaringType());
        return apply(signature.getMethod(), targetClass, joinPoint::proceed);
    }

    /**
     * Advisor 注册方式的入口。
     *
     * @param invocation 方法调用
     * @return 业务方法返回值
     * @throws Throwable 业务方法异常原样传播
     */
    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Class<?> targetClass = SecurityAnnotations.targetClass(invocation.getThis(), invocation.getMethod().getDeclaringClass());
        return apply(invocation.getMethod(), targetClass, invocation::proceed);
    }

    private Object apply(Method method, Class<?> targetClass, SecuredInvocation invocation) throws Throwable {
        DataScope dataScope = SecurityAnnotations.resolve(method, targetClass, DataScope.class);
        if (dataScope == null) {
            return invocation.proceed();
        }
        String scope = dataScope.value() == null ? "" : dataScope.value().trim();
        if (scope.isEmpty()) {
            denied();
            throw new PermissionDeniedException();
        }
        AccessSubject subject = currentSubject();
        DataScopeRequest request = DataScopeRequest.of(scope, subject);
        DataScopeAuthorizationService authorizationService =
                authorizationServiceSupplier == null ? null : authorizationServiceSupplier.get();
        if (authorizationService != null) {
            AuthorizationDecision decision = authorizationService.decide(request);
            if (!decision.allowed() && !"default".equals(decision.policyId())) {
                denied();
                throw new PermissionDeniedException();
            }
        }
        boolean pushed = DataScopeContext.push(request);
        try {
            return invocation.proceed();
        } finally {
            if (pushed) {
                DataScopeContext.pop();
            }
        }
    }

    private void denied() {
        metrics.increment(ChaosMeterNames.SECURITY_ACCESS_DENIED, ChaosMeterNames.TAG_SOURCE, "data-scope");
    }

    private AccessSubject currentSubject() {
        AccessSubjectFactory factory = subjectFactorySupplier == null ? null : subjectFactorySupplier.get();
        return SecurityUtils.currentUser()
                .map(user -> factory != null ? factory.apply(user) : AccessSubject.from(user))
                .orElse(AccessSubject.ANONYMOUS);
    }
}
