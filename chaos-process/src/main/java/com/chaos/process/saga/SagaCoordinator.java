package com.chaos.process.saga;

import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.ContextSnapshot;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 编排式 Saga 协调器：按顺序执行步骤，任一步失败时先补偿失败步骤本身（可由 {@link SagaStep#compensateOnFailure()}
 * 关闭），再按已完成步骤的逆序补偿。
 *
 * <p>两种用法：</p>
 * <ul>
 *     <li>{@link #execute(String, List, Object)}：只在内存中记录进度，进程在两步之间崩溃时不会补偿。
 *     适合补偿失败可以接受、或另有对账兜底的流程。</li>
 *     <li>{@link #execute(SagaDefinition, Object)}：配置了 {@link SagaStateRepository} 时每一步成功后保存进度，
 *     同时捕获当前线程 {@link RequestContext}（租户、用户、链路 ID），进程崩溃后由 {@link #recover()}
 *     还原请求上下文并接管补偿。定义必须在构造时注册，否则重启后找不到步骤。</li>
 * </ul>
 *
 * <p>恢复语义：实例在 {@link SagaStatus#RUNNING} 状态超过 {@code staleAfter} 未更新时视为执行进程已经崩溃，
 * 崩溃时正在执行的那一步可能已经生效，因此也会被补偿。所以每一步的补偿都必须幂等，并且能处理
 * “正向操作没有发生”的情况（例如按业务单号释放库存，不存在则直接返回）。{@code staleAfter} 必须大于单步最长耗时，
 * 否则仍在执行的实例会被误接管；被接管的执行进程在下一次保存进度时发现版本冲突，会停止执行并交给恢复流程。</p>
 *
 * <p>任何一步补偿失败都会继续执行剩余补偿，失败汇总记录在结果中；持久化模式下实例进入
 * {@link SagaStatus#COMPENSATION_FAILED}，恢复任务按 {@code maxAttempts} 重试未成功的补偿。恢复任务每次接管实例都计入
 * {@code attempts}：补偿过程中反复崩溃而停在 {@link SagaStatus#COMPENSATING} 的实例达到上限后转为
 * {@link SagaStatus#COMPENSATION_FAILED}；上下文无法解码（类型改名、JSON 不兼容）的实例直接转为
 * {@link SagaStatus#COMPENSATION_FAILED}，均记录 “manual intervention required” 错误日志等待人工处理。
 * 单个实例恢复失败不影响同批其他实例。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SagaCoordinator {

    private static final Logger LOGGER = LoggerFactory.getLogger(SagaCoordinator.class);

    private final ChaosMetrics metrics;

    private final SagaStateRepository repository;

    private final Map<String, SagaDefinition<?>> definitions;

    private final Clock clock;

    private final Duration staleAfter;

    private final int maxAttempts;

    private final int batchSize;

    /**
     * 创建不带指标上报、不持久化的 Saga 协调器。
     */
    public SagaCoordinator() {
        this(NoopChaosMetrics.instance());
    }

    /**
     * 创建不持久化的 Saga 协调器。
     *
     * @param metrics 指标记录器，为空时回退至空实现
     */
    public SagaCoordinator(ChaosMetrics metrics) {
        this(metrics, null, List.of(), Clock.systemUTC(), Duration.ofMinutes(5), 5, 50);
    }

    /**
     * 创建 Saga 协调器。
     *
     * @param metrics 指标记录器，为空时回退至空实现
     * @param repository 状态存储；为 {@code null} 时 {@link #execute(SagaDefinition, Object)} 不持久化
     * @param definitions 可恢复的 Saga 定义，名称不能重复
     * @param clock 时钟
     * @param staleAfter 实例多久未更新视为执行进程已崩溃，必须大于单步最长耗时
     * @param maxAttempts 补偿失败后恢复任务的最大重试次数
     * @param batchSize 每轮恢复最多处理的实例数
     */
    public SagaCoordinator(
            ChaosMetrics metrics,
            SagaStateRepository repository,
            List<? extends SagaDefinition<?>> definitions,
            Clock clock,
            Duration staleAfter,
            int maxAttempts,
            int batchSize) {
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.repository = repository;
        this.definitions = new LinkedHashMap<>();
        for (SagaDefinition<?> definition : definitions == null ? List.<SagaDefinition<?>>of() : definitions) {
            if (this.definitions.putIfAbsent(definition.name(), definition) != null) {
                throw new IllegalArgumentException("duplicate saga definition: " + definition.name());
            }
        }
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.staleAfter = Objects.requireNonNull(staleAfter, "staleAfter must not be null");
        this.maxAttempts = Math.max(maxAttempts, 1);
        this.batchSize = Math.max(batchSize, 1);
    }

    /**
     * 执行一次性 Saga 流程（不持久化），正向失败时立即逆向补偿。
     *
     * @param sagaName Saga 流程名称
     * @param steps 有序 Saga 步骤列表，不能为空
     * @param context 跨步骤共享上下文
     * @param <C> 上下文类型
     * @return 执行与补偿结果快照
     */
    public <C> SagaExecutionResult execute(String sagaName, List<? extends SagaStep<C>> steps, C context) {
        if (sagaName == null || sagaName.isBlank()) {
            throw new IllegalArgumentException("sagaName must not be blank");
        }
        Objects.requireNonNull(steps, "steps must not be null");
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("steps must not be empty");
        }
        List<SagaStep<C>> completedSteps = new ArrayList<>(steps.size());
        List<String> executedNames = new ArrayList<>(steps.size());
        for (SagaStep<C> step : steps) {
            Objects.requireNonNull(step, "step must not be null");
            try {
                step.execute(context);
                completedSteps.add(step);
                executedNames.add(step.name());
            } catch (RuntimeException failure) {
                List<SagaStep<C>> stepsToCompensate = new ArrayList<>(completedSteps);
                if (step.compensateOnFailure()) {
                    // 失败步骤可能已部分生效（远程调用超时等），与崩溃恢复一致一并补偿。
                    stepsToCompensate.add(step);
                }
                return compensateInMemory(sagaName, stepsToCompensate, executedNames, failure, context);
            }
        }
        metrics.increment(ChaosMeterNames.PROCESS_SAGA_EXECUTIONS, "saga", sagaName, ChaosMeterNames.TAG_OUTCOME, "completed");
        return new SagaExecutionResult(true, executedNames, List.of(), null, List.of());
    }

    /**
     * 执行已注册的 Saga 定义。配置了状态存储时每一步成功后保存进度，进程崩溃后可由 {@link #recover()} 补偿。
     *
     * @param definition Saga 定义；持久化模式下必须已在构造时注册
     * @param context 上下文
     * @param <C> 上下文类型
     * @return 执行与补偿结果快照
     */
    public <C> SagaExecutionResult execute(SagaDefinition<C> definition, C context) {
        Objects.requireNonNull(definition, "definition must not be null");
        if (repository == null) {
            return execute(definition.name(), definition.steps(), context);
        }
        if (definitions.get(definition.name()) != definition) {
            throw new IllegalStateException("saga definition " + definition.name()
                    + " is not registered; register it as a bean so that it can be recovered after restart");
        }
        Instant now = clock.instant();
        String tenantId = RequestContext.tenantId();
        String userId = RequestContext.userId();
        String traceId = RequestContext.current().map(RequestContextSnapshot::traceId).orElse("");
        SagaInstance instance = new SagaInstance(
                UUID.randomUUID().toString(),
                definition.name(),
                tenantId,
                userId,
                traceId,
                SagaStatus.RUNNING,
                List.of(),
                List.of(),
                definition.contextEncoder().apply(context),
                null,
                0,
                0L,
                now,
                now);
        repository.insert(instance);
        List<String> executedNames = new ArrayList<>();
        for (SagaStep<C> step : definition.steps()) {
            try {
                step.execute(context);
            } catch (RuntimeException failure) {
                return compensatePersistent(definition, instance, step, context, failure);
            }
            executedNames.add(step.name());
            // 最后一步与完成状态在同一次更新中写入，避免崩溃后把已经全部成功的实例误补偿。
            SagaStatus status = executedNames.size() == definition.steps().size()
                    ? SagaStatus.COMPLETED
                    : SagaStatus.RUNNING;
            SagaInstance next = advance(instance, status, executedNames, instance.compensatedSteps(),
                    definition.contextEncoder().apply(context), instance.lastError(), instance.attempts());
            if (!repository.update(next, instance.version())) {
                return takenOver(definition.name(), instance.sagaId(), executedNames);
            }
            instance = next;
        }
        metrics.increment(ChaosMeterNames.PROCESS_SAGA_EXECUTIONS, "saga", definition.name(), ChaosMeterNames.TAG_OUTCOME, "completed");
        return new SagaExecutionResult(true, executedNames, List.of(), null, List.of());
    }

    /**
     * 执行一轮恢复：接管长时间未更新的实例并还原发起时的租户/用户上下文执行补偿。
     *
     * <p>未配置状态存储时直接返回 0。实例对应的定义未注册时推进 {@code updated_at} 并记录错误摘要退避，
     * 防止死记录长期占据 {@code order by updated_at limit} 队列头部导致其他实例饥饿。</p>
     *
     * @return 本轮接管并处理的实例数
     */
    public int recover() {
        if (repository == null) {
            return 0;
        }
        Instant staleBefore = clock.instant().minus(staleAfter);
        int handled = 0;
        for (SagaInstance candidate : repository.findRecoverable(staleBefore, maxAttempts, batchSize)) {
            // 单个实例失败（存储异常、补偿过程抛出的非预期异常等）只记录日志，不影响本批其余实例。
            try {
                if (recoverCandidate(candidate)) {
                    handled++;
                }
            } catch (RuntimeException ex) {
                LOGGER.error("Saga instance {} ({}) recovery failed, will retry in a later round",
                        candidate.sagaId(), candidate.sagaName(), ex);
                metrics.increment(ChaosMeterNames.PROCESS_SAGA_RECOVERIES, "saga", candidate.sagaName(),
                        ChaosMeterNames.TAG_OUTCOME, "error");
            }
        }
        return handled;
    }

    private boolean recoverCandidate(SagaInstance candidate) {
        SagaDefinition<?> definition = definitions.get(candidate.sagaName());
        if (definition == null) {
            LOGGER.warn("Saga instance {} cannot be recovered: definition {} is not registered",
                    candidate.sagaId(), candidate.sagaName());
            SagaInstance deferred = advance(
                    candidate,
                    candidate.status(),
                    candidate.completedSteps(),
                    candidate.compensatedSteps(),
                    candidate.context(),
                    "saga definition not registered: " + candidate.sagaName(),
                    candidate.attempts());
            repository.update(deferred, candidate.version());
            metrics.increment(ChaosMeterNames.PROCESS_SAGA_RECOVERIES, "saga", candidate.sagaName(),
                    ChaosMeterNames.TAG_OUTCOME, "definition_missing");
            return false;
        }
        return recoverOneWithContext(definition, candidate);
    }

    /**
     * 按状态分页查询持久化 Saga 实例。
     *
     * @param status 状态
     * @param offset 起始偏移量
     * @param limit 单页条数上限
     * @return 实例列表；未配置状态存储时返回空列表
     */
    public List<SagaInstance> findByStatus(SagaStatus status, int offset, int limit) {
        Objects.requireNonNull(status, "status must not be null");
        if (repository == null) {
            return List.of();
        }
        return repository.findByStatus(status, offset, limit);
    }

    /**
     * 人工触发单条补偿失败（{@link SagaStatus#COMPENSATION_FAILED}）Saga 实例立即重试补偿（不受 {@code maxAttempts} 限制）。
     *
     * @param sagaId Saga 实例 ID
     * @return 全部剩余步骤补偿成功并转为 {@link SagaStatus#COMPENSATED} 时返回 {@code true}
     */
    public boolean retryCompensation(String sagaId) {
        if (repository == null || sagaId == null || sagaId.isBlank()) {
            return false;
        }
        Optional<SagaInstance> found = repository.findById(sagaId.trim());
        if (found.isEmpty()) {
            return false;
        }
        SagaInstance candidate = found.get();
        if (candidate.status() != SagaStatus.COMPENSATION_FAILED) {
            return false;
        }
        SagaDefinition<?> definition = definitions.get(candidate.sagaName());
        if (definition == null) {
            throw new IllegalStateException("saga definition " + candidate.sagaName() + " is not registered");
        }
        return retryOneWithContext(definition, candidate);
    }

    /**
     * 人工干预完成后将未终结的异常 Saga 标记为已解决（{@link SagaStatus#COMPENSATED}），附带处理说明。
     *
     * @param sagaId Saga 实例 ID
     * @param reason 人工处理原因说明
     * @return 更新成功返回 {@code true}
     */
    public boolean markResolved(String sagaId, String reason) {
        if (repository == null || sagaId == null || sagaId.isBlank()) {
            return false;
        }
        Optional<SagaInstance> found = repository.findById(sagaId.trim());
        if (found.isEmpty() || found.get().status().terminal()) {
            return false;
        }
        SagaInstance current = found.get();
        String note = "RESOLVED: " + (reason == null || reason.isBlank() ? "manual intervention" : reason.trim());
        SagaInstance resolved = advance(
                current,
                SagaStatus.COMPENSATED,
                current.completedSteps(),
                current.compensatedSteps(),
                current.context(),
                note,
                current.attempts());
        return repository.update(resolved, current.version());
    }

    /**
     * 清理早于指定时间的终态（{@code COMPLETED} / {@code COMPENSATED}）Saga 记录。
     *
     * @param before 截止时间
     * @param limit 单批最大删除条数
     * @return 实际删除条数
     */
    public int deleteTerminalBefore(Instant before, int limit) {
        Objects.requireNonNull(before, "before must not be null");
        if (repository == null) {
            return 0;
        }
        return repository.deleteTerminalBefore(before, Math.max(limit, 1));
    }

    private <C> boolean recoverOneWithContext(SagaDefinition<C> definition, SagaInstance candidate) {
        ContextSnapshot previous = ContextPropagation.capture();
        try {
            restoreInstanceContext(candidate);
            return recoverOne(definition, candidate);
        } finally {
            restorePreviousContext(previous);
        }
    }

    private <C> boolean retryOneWithContext(SagaDefinition<C> definition, SagaInstance candidate) {
        ContextSnapshot previous = ContextPropagation.capture();
        try {
            restoreInstanceContext(candidate);
            // 先解码再认领：解码失败时异常直接抛给人工调用方，实例保持 COMPENSATION_FAILED，不会卡在 COMPENSATING。
            C context = definition.contextDecoder().apply(candidate.context());
            SagaInstance claimed = advance(
                    candidate,
                    SagaStatus.COMPENSATING,
                    candidate.completedSteps(),
                    candidate.compensatedSteps(),
                    candidate.context(),
                    candidate.lastError(),
                    candidate.attempts());
            if (!repository.update(claimed, candidate.version())) {
                return false;
            }
            SagaExecutionResult result = compensateSteps(definition, claimed, context, null, false);
            return result.compensationFailures().isEmpty();
        } finally {
            restorePreviousContext(previous);
        }
    }

    /**
     * 清空当前线程的全部上下文（租户、数据权限等）后只还原发起时的请求上下文：同一批恢复的上一个实例在补偿中
     * 残留的租户上下文不能带到下一个实例。
     */
    private static void restoreInstanceContext(SagaInstance instance) {
        ContextPropagation.clearAll();
        RequestContext.set(new RequestContextSnapshot(
                instance.traceId(),
                "",
                instance.tenantId(),
                instance.userId(),
                "",
                ""));
    }

    private static void restorePreviousContext(ContextSnapshot previous) {
        ContextPropagation.clearAll();
        ContextPropagation.restore(previous);
    }

    private <C> boolean recoverOne(SagaDefinition<C> definition, SagaInstance candidate) {
        List<String> stepsToCompensate = new ArrayList<>(candidate.completedSteps());
        if (candidate.status() == SagaStatus.RUNNING && stepsToCompensate.size() < definition.steps().size()) {
            // 崩溃时正在执行的那一步可能已经生效，一并补偿；先写入实例，避免恢复进程再次崩溃后遗漏。
            stepsToCompensate.add(definition.steps().get(stepsToCompensate.size()).name());
        }
        if (candidate.status() == SagaStatus.COMPENSATING && candidate.attempts() >= maxAttempts) {
            // 恢复补偿反复中断（例如补偿过程中进程崩溃），次数耗尽后转人工，避免无限重试。
            String reason = "saga recovery attempts exhausted"
                    + (candidate.lastError() == null ? "" : "; last error: " + candidate.lastError());
            return giveUp(definition, candidate, stepsToCompensate, reason, candidate.attempts(),
                    "attempts_exhausted", null);
        }
        C context;
        try {
            context = definition.contextDecoder().apply(candidate.context());
        } catch (RuntimeException decodeError) {
            // 上下文无法解码（上下文类型改名、JSON 不兼容等）时重试没有意义，直接转人工。
            return giveUp(definition, candidate, stepsToCompensate,
                    "saga context cannot be decoded: " + describe(decodeError),
                    Math.max(candidate.attempts() + 1, maxAttempts), "context_undecodable", decodeError);
        }
        // 每次恢复尝试都计数：补偿过程中进程崩溃时实例停在 COMPENSATING，下一轮按次数判断是否转人工。
        SagaInstance claimed = advance(candidate, SagaStatus.COMPENSATING, stepsToCompensate,
                candidate.compensatedSteps(), candidate.context(), candidate.lastError(), candidate.attempts() + 1);
        if (!repository.update(claimed, candidate.version())) {
            return false;
        }
        SagaExecutionResult result = compensateSteps(definition, claimed, context, null, true);
        metrics.increment(ChaosMeterNames.PROCESS_SAGA_RECOVERIES, "saga", definition.name(), ChaosMeterNames.TAG_OUTCOME,
                result.compensationFailures().isEmpty() ? "compensated" : "compensation_failed");
        LOGGER.warn("Saga instance {} ({}) recovered by compensation, compensatedSteps={}, failures={}",
                claimed.sagaId(), definition.name(), result.compensatedSteps(), result.compensationFailures().size());
        return true;
    }

    /**
     * 放弃自动恢复：实例转为 {@link SagaStatus#COMPENSATION_FAILED}（次数不低于上限，恢复任务不再处理），等待人工
     * {@link #retryCompensation(String)} 或 {@link #markResolved(String, String)}。
     */
    private boolean giveUp(SagaDefinition<?> definition, SagaInstance candidate, List<String> stepsToCompensate,
            String reason, int attempts, String outcome, Throwable cause) {
        SagaInstance failed = advance(candidate, SagaStatus.COMPENSATION_FAILED, stepsToCompensate,
                candidate.compensatedSteps(), candidate.context(), reason, attempts);
        if (!repository.update(failed, candidate.version())) {
            return false;
        }
        LOGGER.error("Saga instance {} ({}) cannot be recovered automatically ({}), manual intervention required",
                candidate.sagaId(), definition.name(), reason, cause);
        metrics.increment(ChaosMeterNames.PROCESS_SAGA_RECOVERIES, "saga", definition.name(),
                ChaosMeterNames.TAG_OUTCOME, outcome);
        return true;
    }

    private <C> SagaExecutionResult compensatePersistent(SagaDefinition<C> definition, SagaInstance instance,
            SagaStep<C> failedStep, C context, RuntimeException failure) {
        List<String> stepsToCompensate = new ArrayList<>(instance.completedSteps());
        if (failedStep.compensateOnFailure()) {
            // 失败步骤可能已部分生效，与崩溃恢复一致一并补偿；先写入实例，避免补偿过程中崩溃后遗漏。
            stepsToCompensate.add(failedStep.name());
        }
        SagaInstance compensating = advance(instance, SagaStatus.COMPENSATING, stepsToCompensate,
                instance.compensatedSteps(), definition.contextEncoder().apply(context), describe(failure),
                instance.attempts());
        if (!repository.update(compensating, instance.version())) {
            return takenOver(definition.name(), instance.sagaId(), instance.completedSteps());
        }
        SagaExecutionResult result = compensateSteps(definition, compensating, context, failure, false);
        return new SagaExecutionResult(result.completed(), instance.completedSteps(), result.compensatedSteps(),
                result.failure(), result.compensationFailures());
    }

    /**
     * 按逆序补偿 {@code instance.completedSteps()} 中尚未补偿的步骤，每补偿成功一步保存一次进度。
     *
     * @param attemptCounted 本次尝试是否已在认领时计入 {@code attempts}（恢复任务）；否则补偿失败时再计数
     */
    private <C> SagaExecutionResult compensateSteps(SagaDefinition<C> definition, SagaInstance instance, C context,
            RuntimeException failure, boolean attemptCounted) {
        List<String> compensated = new ArrayList<>(instance.compensatedSteps());
        List<RuntimeException> compensationFailures = new ArrayList<>();
        SagaInstance current = instance;
        List<String> completed = instance.completedSteps();
        for (int i = completed.size() - 1; i >= 0; i--) {
            String stepName = completed.get(i);
            if (compensated.contains(stepName)) {
                continue;
            }
            SagaStep<C> step = definition.step(stepName);
            if (step == null) {
                compensationFailures.add(new IllegalStateException("step " + stepName + " no longer exists in saga "
                        + definition.name()));
                continue;
            }
            try {
                step.compensate(context);
                compensated.add(stepName);
                SagaInstance next = advance(current, SagaStatus.COMPENSATING, completed, compensated,
                        current.context(), current.lastError(), current.attempts());
                if (!repository.update(next, current.version())) {
                    return takenOver(definition.name(), current.sagaId(), completed);
                }
                current = next;
            } catch (RuntimeException compensationError) {
                if (failure != null) {
                    failure.addSuppressed(compensationError);
                }
                compensationFailures.add(compensationError);
            }
        }
        boolean clean = compensationFailures.isEmpty();
        SagaInstance finished = advance(current, clean ? SagaStatus.COMPENSATED : SagaStatus.COMPENSATION_FAILED,
                completed, compensated, current.context(),
                clean ? current.lastError() : describe(compensationFailures.get(0)),
                clean || attemptCounted ? current.attempts() : current.attempts() + 1);
        if (!repository.update(finished, current.version())) {
            return takenOver(definition.name(), current.sagaId(), completed);
        }
        if (!clean && finished.attempts() >= maxAttempts) {
            LOGGER.error("Saga instance {} ({}) compensation failed {} time(s), manual intervention required",
                    finished.sagaId(), definition.name(), finished.attempts());
        }
        metrics.increment(ChaosMeterNames.PROCESS_SAGA_EXECUTIONS, "saga", definition.name(), ChaosMeterNames.TAG_OUTCOME,
                clean ? "compensated" : "compensation_failed");
        return new SagaExecutionResult(false, completed, compensated, failure, compensationFailures);
    }

    private <C> SagaExecutionResult compensateInMemory(String sagaName, List<SagaStep<C>> completedSteps,
            List<String> executedNames, RuntimeException failure, C context) {
        List<String> compensatedNames = new ArrayList<>(completedSteps.size());
        List<RuntimeException> compensationFailures = new ArrayList<>();
        for (int i = completedSteps.size() - 1; i >= 0; i--) {
            SagaStep<C> doneStep = completedSteps.get(i);
            try {
                doneStep.compensate(context);
                compensatedNames.add(doneStep.name());
            } catch (RuntimeException compensationError) {
                failure.addSuppressed(compensationError);
                compensationFailures.add(compensationError);
            }
        }
        String statusTag = compensationFailures.isEmpty() ? "compensated" : "compensation_failed";
        metrics.increment(ChaosMeterNames.PROCESS_SAGA_EXECUTIONS, "saga", sagaName, ChaosMeterNames.TAG_OUTCOME, statusTag);
        return new SagaExecutionResult(false, executedNames, compensatedNames, failure, compensationFailures);
    }

    private SagaExecutionResult takenOver(String sagaName, String sagaId, List<String> executedNames) {
        // 版本冲突说明恢复任务已接管该实例（staleAfter 小于实际单步耗时），本进程停止推进，由恢复流程补偿。
        LOGGER.warn("Saga instance {} ({}) was taken over by recovery; stop executing", sagaId, sagaName);
        metrics.increment(ChaosMeterNames.PROCESS_SAGA_EXECUTIONS, "saga", sagaName, ChaosMeterNames.TAG_OUTCOME, "taken_over");
        return new SagaExecutionResult(false, executedNames, List.of(),
                new IllegalStateException("saga instance " + sagaId + " was taken over by recovery"), List.of());
    }

    private SagaInstance advance(SagaInstance instance, SagaStatus status, List<String> completedSteps,
            List<String> compensatedSteps, String context, String lastError, int attempts) {
        return new SagaInstance(
                instance.sagaId(),
                instance.sagaName(),
                instance.tenantId(),
                instance.userId(),
                instance.traceId(),
                status,
                completedSteps,
                compensatedSteps,
                context,
                lastError,
                attempts,
                instance.version() + 1,
                instance.createdAt(),
                clock.instant());
    }

    private static String describe(Throwable error) {
        return error.getClass().getName() + (error.getMessage() == null ? "" : ": " + error.getMessage());
    }
}
