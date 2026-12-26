package com.chaos.ai.support;

import com.chaos.ai.tool.ToolCallback;
import com.chaos.ai.tool.ToolRegistry;
import com.chaos.core.annotation.Beta;

import java.time.Clock;
import java.time.Duration;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 外部 AI 客户端调用 {@code confirm = true} 的工具时先登记，由发起人在业务系统内确认后才执行。
 *
 * <p>确认必须来自业务系统自己的界面：如果把确认也做成工具，模型可以自己批准自己。业务在已登录的接口中调用
 * {@link #find} 展示参数，再调用 {@link #approve} 或 {@link #reject}。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public final class ToolConfirmations {

    private static final String CHANNEL = "confirmation";

    private static final Duration OUTCOME_TTL = Duration.ofDays(1);

    private final ToolConfirmationStore store;
    private final ToolRegistry registry;
    private final ToolInvoker invoker;
    private final Duration ttl;
    private final Clock clock;

    public ToolConfirmations(ToolConfirmationStore store, ToolRegistry registry, ToolInvoker invoker, Duration ttl,
                             Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.invoker = Objects.requireNonNull(invoker, "invoker");
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 登记当前用户的调用。
     *
     * @throws IllegalStateException 没有登录用户，无法确定由谁确认
     */
    public ToolConfirmation request(String channel, ToolCallback tool, String argumentsJson) {
        CallContext context = CallContext.capture();
        if (context.userId() == null) {
            throw new IllegalStateException("a confirmable tool call requires an authenticated user");
        }
        ToolConfirmation confirmation = new ToolConfirmation(UUID.randomUUID().toString(), tool.spec().name(),
                argumentsJson, context.tenantId(), context.userId(), clock.instant().plus(ttl));
        store.save(confirmation, ttl);
        invoker.publish(channel, confirmation.tool(), ToolCallEvent.Outcome.PENDING, Duration.ZERO);
        return confirmation;
    }

    /**
     * 查询当前用户的待确认调用；不存在、已过期或属于他人时为空。
     */
    public Optional<ToolConfirmation> find(String id) {
        CallContext context = CallContext.capture();
        String tenantId = context.tenantId() == null ? "" : context.tenantId();
        return store.find(id).filter(confirmation -> confirmation.userId().equals(context.userId())
                && confirmation.tenantId().equals(tenantId));
    }

    /**
     * 确认并在当前用户上下文中执行，只会执行一次。
     *
     * @throws NoSuchElementException 不存在、已过期、已处理或属于他人
     */
    public ToolInvoker.Result approve(String id) {
        ToolConfirmation confirmation = take(id);
        ToolCallback tool = registry.find(confirmation.tool()).orElseThrow(
                () -> new NoSuchElementException("tool is no longer available: " + confirmation.tool()));
        // 先记下“执行中”：执行过程中服务中断时，调用方看到的是结果未知，而不是可以重来
        saveOutcome(confirmation, ToolConfirmationOutcome.Status.RUNNING, "");
        ToolInvoker.Result result = invoker.invoke(CHANNEL, tool, confirmation.argumentsJson());
        saveOutcome(confirmation, result.error() ? ToolConfirmationOutcome.Status.FAILED
                : ToolConfirmationOutcome.Status.SUCCEEDED, result.text());
        return result;
    }

    /**
     * 拒绝执行。
     *
     * @throws NoSuchElementException 不存在、已过期、已处理或属于他人
     */
    public void reject(String id) {
        ToolConfirmation confirmation = take(id);
        saveOutcome(confirmation, ToolConfirmationOutcome.Status.REJECTED, "");
        invoker.publish(CHANNEL, confirmation.tool(), ToolCallEvent.Outcome.REJECTED, Duration.ZERO);
    }

    /**
     * 查询当前用户发起的调用现在的结果。处理结果至少保留一天。
     *
     * @since 4.4.0
     */
    public ToolConfirmationOutcome outcome(String id) {
        CallContext context = CallContext.capture();
        String userId = context.userId() == null ? "" : context.userId();
        String tenantId = context.tenantId() == null ? "" : context.tenantId();
        if (find(id).isPresent()) {
            return new ToolConfirmationOutcome(id, tenantId, userId, ToolConfirmationOutcome.Status.PENDING, "");
        }
        return store.findOutcome(id)
                .filter(outcome -> outcome.userId().equals(userId) && outcome.tenantId().equals(tenantId))
                .orElseGet(() -> new ToolConfirmationOutcome(id, tenantId, userId,
                        ToolConfirmationOutcome.Status.EXPIRED, ""));
    }

    private void saveOutcome(ToolConfirmation confirmation, ToolConfirmationOutcome.Status status, String text) {
        Duration keep = ttl.compareTo(OUTCOME_TTL) > 0 ? ttl : OUTCOME_TTL;
        store.saveOutcome(new ToolConfirmationOutcome(confirmation.id(), confirmation.tenantId(),
                confirmation.userId(), status, text), keep);
    }

    private ToolConfirmation take(String id) {
        // 先核对本人再删除，否则他人猜到编号就能作废这次确认
        return find(id).filter(confirmation -> store.remove(confirmation.id()))
                .orElseThrow(() -> new NoSuchElementException("tool confirmation not found or expired"));
    }
}
