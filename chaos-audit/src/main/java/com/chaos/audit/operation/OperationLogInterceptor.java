package com.chaos.audit.operation;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditAttributeKeys;
import com.chaos.audit.AuditAttributes;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.core.change.DataChange;
import com.chaos.core.change.DataChangeRecorder;
import com.chaos.core.context.ContextMdcKeys;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.BizException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.expression.Expression;
import org.springframework.expression.common.TemplateParserContext;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;

/**
 * {@link OperationLog} 的方法拦截器：方法结束后发布操作日志审计事件。
 *
 * <p>日志通过 {@link AuditEventPublisher} 发布（通常是异步、带脱敏的发布器），发布失败不影响业务结果，
 * 业务异常原样抛出。失败原因：业务拒绝（{@link BizException}）记录其提示，其他异常只记录类型，避免把内部信息写进可查询的日志。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class OperationLogInterceptor implements MethodInterceptor {

    private static final Logger LOGGER = LoggerFactory.getLogger(OperationLogInterceptor.class);

    private static final int MAX_VALUE_LENGTH = 200;

    private final AuditEventPublisher auditEventPublisher;

    private final Function<List<DataChange>, String> changesSerializer;

    private final SpelExpressionParser parser = new SpelExpressionParser();

    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();

    private final Map<String, Expression> templates = new ConcurrentHashMap<>();

    /**
     * 创建拦截器。
     *
     * @param auditEventPublisher 审计事件发布器
     * @param changesSerializer 数据变更序列化（通常为 JSON）
     */
    public OperationLogInterceptor(AuditEventPublisher auditEventPublisher,
            Function<List<DataChange>, String> changesSerializer) {
        this.auditEventPublisher = Objects.requireNonNull(auditEventPublisher, "auditEventPublisher must not be null");
        this.changesSerializer = Objects.requireNonNull(changesSerializer, "changesSerializer must not be null");
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Method method = AopUtils.getMostSpecificMethod(invocation.getMethod(),
                invocation.getThis() == null ? invocation.getMethod().getDeclaringClass() : invocation.getThis().getClass());
        OperationLog operationLog = AnnotatedElementUtils.findMergedAnnotation(method, OperationLog.class);
        if (operationLog == null) {
            return invocation.proceed();
        }
        long startNanos = System.nanoTime();
        DataChangeRecorder.Scope scope = operationLog.recordChanges() ? DataChangeRecorder.open() : null;
        Object result = null;
        Throwable error = null;
        try {
            result = invocation.proceed();
            return result;
        } catch (Throwable ex) {
            error = ex;
            throw ex;
        } finally {
            List<DataChange> changes = scope == null ? List.of() : scope.changes();
            boolean truncated = scope != null && scope.truncated();
            if (scope != null) {
                scope.close();
            }
            publish(operationLog, method, invocation.getArguments(), result, error, changes, truncated,
                    (System.nanoTime() - startNanos) / 1_000_000);
        }
    }

    private void publish(OperationLog operationLog, Method method, Object[] arguments, Object result, Throwable error,
            List<DataChange> changes, boolean truncated, long durationMs) {
        try {
            RequestContextSnapshot context = RequestContext.current().orElse(null);
            AuditAttributes attributes = AuditAttributes.create()
                    .putIfNotBlank(AuditAttributeKeys.MODULE, operationLog.module())
                    .putIfNotBlank(AuditAttributeKeys.DESCRIPTION, describe(operationLog, method, arguments, result, error))
                    .putIfNotBlank(AuditAttributeKeys.DURATION_MS, String.valueOf(durationMs));
            if (error != null) {
                attributes.putIfNotBlank(AuditAttributeKeys.ERROR_TYPE, error.getClass().getName());
            }
            if (!changes.isEmpty()) {
                attributes.putIfNotBlank(AuditAttributeKeys.CHANGES, changesSerializer.apply(changes));
                if (truncated) {
                    attributes.put(AuditAttributeKeys.CHANGES_TRUNCATED, "true");
                }
            }
            AuditEvent event = AuditEvent.builder(
                            AuditAction.OPERATION_PREFIX + operationLog.module() + "." + operationLog.action(),
                            error == null ? AuditOutcome.SUCCESS : AuditOutcome.FAILURE)
                    .principalId(context == null ? null : context.userId())
                    .tenantId(context == null ? null : context.tenantId())
                    .traceId(context == null ? null : context.traceId())
                    .ip(MDC.get(ContextMdcKeys.IP))
                    .uri(MDC.get(ContextMdcKeys.URI))
                    .reason(error == null ? null : reason(error))
                    .attributes(attributes.build())
                    .build();
            auditEventPublisher.publish(event);
        } catch (RuntimeException ex) {
            // 日志失败不能影响业务结果。
            LOGGER.warn("Failed to publish operation log {}.{}", operationLog.module(), operationLog.action(), ex);
        }
    }

    private String describe(OperationLog operationLog, Method method, Object[] arguments, Object result,
            Throwable error) {
        String template = operationLog.description();
        if (template.isBlank()) {
            return "";
        }
        try {
            Expression expression = templates.computeIfAbsent(template,
                    key -> parser.parseExpression(key, new TemplateParserContext()));
            SimpleEvaluationContext evaluation = SimpleEvaluationContext.forReadOnlyDataBinding()
                    .withInstanceMethods().build();
            String[] names = parameterNames.getParameterNames(method);
            for (int i = 0; i < arguments.length; i++) {
                evaluation.setVariable(names != null && i < names.length ? names[i] : "p" + i, arguments[i]);
            }
            evaluation.setVariable("result", result);
            evaluation.setVariable("error", error);
            return truncate(String.valueOf(expression.getValue(evaluation)));
        } catch (RuntimeException ex) {
            LOGGER.debug("Operation log description '{}' could not be evaluated", template, ex);
            return truncate(template);
        }
    }

    private static String reason(Throwable error) {
        return error instanceof BizException ? truncate(error.getMessage()) : error.getClass().getSimpleName();
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_VALUE_LENGTH * 2 ? value : value.substring(0, MAX_VALUE_LENGTH * 2) + "…";
    }
}
