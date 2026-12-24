package com.chaos.audit.operation;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditAttributeKeys;
import com.chaos.audit.AuditAttributes;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.DefaultAuditAttributeSanitizer;
import com.chaos.audit.AuditOutcome;
import com.chaos.core.change.DataChange;
import com.chaos.core.change.DataChangeRecorder;
import com.chaos.core.context.ContextMdcKeys;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.BizException;
import com.chaos.core.sensitive.SensitiveMasker;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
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
import org.springframework.util.ClassUtils;

/**
 * {@link OperationLog} 的方法拦截器：方法结束后发布操作日志审计事件。
 *
 * <p>日志通过 {@link AuditEventPublisher} 发布（通常是异步、带脱敏的发布器），发布失败不影响业务结果，
 * 业务异常原样抛出。返回 {@code CompletionStage}、{@code Mono} 或 {@code Flux} 的方法在异步结果完成、失败或取消时记录；
 * 响应式方法每次订阅记录一次。失败原因：业务拒绝（{@link BizException}）记录其提示，其他异常只记录类型，避免把内部信息写进可查询的日志。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class OperationLogInterceptor implements MethodInterceptor {

    private static final Logger LOGGER = LoggerFactory.getLogger(OperationLogInterceptor.class);

    private static final int MAX_VALUE_LENGTH = 200;

    private static final boolean REACTOR_PRESENT = ClassUtils.isPresent(
            "reactor.core.publisher.Mono", OperationLogInterceptor.class.getClassLoader());

    static final int MAX_CACHED_TEMPLATES = 1024;

    private static final TemplateParserContext TEMPLATE_PARSER_CONTEXT = new TemplateParserContext();

    private final AuditEventPublisher auditEventPublisher;

    private final Function<List<DataChange>, String> changesSerializer;

    private final SpelExpressionParser parser = new SpelExpressionParser();

    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();

    private final Map<String, Expression> templates = new ConcurrentHashMap<>();

    private final java.util.Set<String> asyncRecordChangesWarned = ConcurrentHashMap.newKeySet();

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
        boolean deferred = false;
        try {
            result = invocation.proceed();
            Completion completion = new Completion(operationLog, method, invocation.getArguments(), startNanos);
            if (result instanceof CompletionStage<?> stage) {
                deferred = true;
                warnChangesNotRecorded(scope, method);
                CallContext context = CallContext.current();
                stage.whenComplete((value, ex) -> completion.finish(value, unwrap(ex), context));
                return result;
            }
            if (REACTOR_PRESENT && ReactiveOperationLogSupport.isReactive(result)) {
                deferred = true;
                warnChangesNotRecorded(scope, method);
                return ReactiveOperationLogSupport.observe(result, completion);
            }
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
            if (!deferred) {
                publish(operationLog, method, invocation.getArguments(), result, error, changes, truncated,
                        (System.nanoTime() - startNanos) / 1_000_000, CallContext.current());
            }
        }
    }

    /**
     * {@code recordChanges = true} 对异步返回值不生效：数据变更按线程收集，异步执行时归集不到。
     * 此前是静默失效，这里对每个方法告警一次，避免以为变更已被记录。
     */
    private void warnChangesNotRecorded(DataChangeRecorder.Scope scope, Method method) {
        if (scope == null) {
            return;
        }
        String signature = method.getDeclaringClass().getName() + "#" + method.getName();
        if (asyncRecordChangesWarned.size() < MAX_CACHED_TEMPLATES && asyncRecordChangesWarned.add(signature)) {
            LOGGER.warn("@OperationLog(recordChanges = true) 对返回 CompletionStage / Mono / Flux 的方法不生效，"
                    + "{} 的数据变更不会写入操作日志；请改为同步方法，或在业务代码里显式记录变更", signature);
        }
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    /**
     * 异步结果的完成回调。数据变更按线程收集，异步执行时无法归集，不记录。
     */
    final class Completion {

        private final OperationLog operationLog;

        private final Method method;

        private final Object[] arguments;

        private final long startNanos;

        private Completion(OperationLog operationLog, Method method, Object[] arguments, long startNanos) {
            this.operationLog = operationLog;
            this.method = method;
            this.arguments = arguments;
            this.startNanos = startNanos;
        }

        /**
         * 从现在重新计时，响应式方法在订阅时才真正执行。
         */
        Completion restart() {
            return new Completion(operationLog, method, arguments, System.nanoTime());
        }

        void finish(Object result, Throwable error, CallContext context) {
            publish(operationLog, method, arguments, result, error, List.of(), false,
                    (System.nanoTime() - startNanos) / 1_000_000, context);
        }
    }

    /**
     * 发起调用时的请求上下文；异步完成时线程已切换，不能再读线程变量。
     *
     * @param request 请求快照，可为 {@code null}
     * @param ip 客户端 IP
     * @param uri 请求 URI
     */
    record CallContext(RequestContextSnapshot request, String ip, String uri) {

        static CallContext current() {
            return of(RequestContext.current().orElse(null));
        }

        static CallContext of(RequestContextSnapshot request) {
            return new CallContext(request, MDC.get(ContextMdcKeys.IP), MDC.get(ContextMdcKeys.URI));
        }
    }

    private void publish(OperationLog operationLog, Method method, Object[] arguments, Object result, Throwable error,
            List<DataChange> changes, boolean truncated, long durationMs, CallContext callContext) {
        try {
            RequestContextSnapshot context = callContext.request();
            AuditAttributes attributes = AuditAttributes.create()
                    .putIfNotBlank(AuditAttributeKeys.MODULE, operationLog.module())
                    .putIfNotBlank(AuditAttributeKeys.DESCRIPTION, describe(operationLog, method, arguments, result, error))
                    .putIfNotBlank(AuditAttributeKeys.TARGET_TYPE, operationLog.targetType())
                    .putIfNotBlank(AuditAttributeKeys.TARGET_ID, targetId(operationLog, method, arguments, result, error))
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
                    .ip(callContext.ip())
                    .uri(callContext.uri())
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
            return truncate(SensitiveMasker.maskLogText(
                    String.valueOf(evaluate(template, method, arguments, result, error))));
        } catch (RuntimeException ex) {
            LOGGER.debug("Operation log description '{}' could not be evaluated", template, ex);
            return truncate(SensitiveMasker.maskLogText(template));
        }
    }

    private String targetId(OperationLog operationLog, Method method, Object[] arguments, Object result,
            Throwable error) {
        String template = operationLog.targetId();
        if (template.isBlank()) {
            return "";
        }
        try {
            Object value = evaluate(template, method, arguments, result, error);
            // 不脱敏：18 位数字 ID 会被当作身份证号打码，之后就无法按对象查询
            return value == null ? "" : truncate(value.toString());
        } catch (RuntimeException ex) {
            // 新建操作失败时没有返回值，属于正常情况；不能像描述那样回退为模板原文，否则会被当成对象标识。
            LOGGER.debug("Operation log targetId '{}' could not be evaluated", template, ex);
            return "";
        }
    }

    private Object evaluate(String template, Method method, Object[] arguments, Object result, Throwable error) {
        SimpleEvaluationContext evaluation = SimpleEvaluationContext.forReadOnlyDataBinding()
                .withInstanceMethods().build();
        String[] names = resolveParameterNames(method);
        for (int i = 0; i < arguments.length; i++) {
            evaluation.setVariable(names != null && i < names.length ? names[i] : "p" + i, arguments[i]);
        }
        evaluation.setVariable("result", result);
        evaluation.setVariable("error", error);
        return resolveTemplate(template).getValue(evaluation);
    }

    private final java.util.concurrent.ConcurrentMap<Method, String[]> parameterNamesCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private String[] resolveParameterNames(Method method) {
        String[] cached = parameterNamesCache.get(method);
        if (cached != null) {
            return cached.length == 0 ? null : cached;
        }
        String[] discovered = parameterNames.getParameterNames(method);
        String[] stored = discovered == null ? new String[0] : discovered;
        if (parameterNamesCache.size() < MAX_CACHED_TEMPLATES) {
            parameterNamesCache.putIfAbsent(method, stored);
        }
        return discovered;
    }

    Expression resolveTemplate(String template) {
        Expression cached = templates.get(template);
        if (cached != null) {
            return cached;
        }
        Expression parsed = parser.parseExpression(template, TEMPLATE_PARSER_CONTEXT);
        if (templates.size() < MAX_CACHED_TEMPLATES) {
            Expression existing = templates.putIfAbsent(template, parsed);
            return existing != null ? existing : parsed;
        }
        return parsed;
    }

    int cachedTemplateCount() {
        return templates.size();
    }

    /**
     * 业务异常记录异常消息，其余异常只记录类名（内部异常消息可能带主机、SQL 等实现细节）。
     *
     * <p>{@code reason} 不经过属性脱敏器，而业务异常消息常常拼进手机号、证件号、卡号，
     * 所以先用 {@link DefaultAuditAttributeSanitizer#maskLongDigitRuns(String)} 打码连续 7 位以上的数字。</p>
     */
    private static String reason(Throwable error) {
        return error instanceof BizException
                ? truncate(DefaultAuditAttributeSanitizer.maskLongDigitRuns(error.getMessage()))
                : error.getClass().getSimpleName();
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_VALUE_LENGTH * 2 ? value : value.substring(0, MAX_VALUE_LENGTH * 2) + "…";
    }
}
