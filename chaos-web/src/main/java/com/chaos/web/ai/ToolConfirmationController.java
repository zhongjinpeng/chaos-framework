package com.chaos.web.ai;

import com.chaos.ai.support.ToolConfirmation;
import com.chaos.ai.support.ToolConfirmationOutcome;
import com.chaos.ai.support.ToolConfirmations;
import com.chaos.ai.support.ToolInvoker;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户在业务系统界面上处理需要确认的工具调用。只有发起人本人可以查看与处理，确认只执行一次。
 *
 * <p>智能体平台换来的令牌不能调用这里：否则模型或编排服务可以批准自己发起的操作。由
 * {@code chaos.ai.mcp.server.confirmation-path} 开启。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@RestController
@RequestMapping("${chaos.ai.mcp.server.confirmation-path}")
public class ToolConfirmationController {

    private final ToolConfirmations confirmations;
    private final BooleanSupplier delegated;

    /**
     * @param confirmations 待确认调用
     * @param delegated     当前令牌是否由智能体平台代表用户持有
     */
    public ToolConfirmationController(ToolConfirmations confirmations, BooleanSupplier delegated) {
        this.confirmations = Objects.requireNonNull(confirmations, "confirmations");
        this.delegated = Objects.requireNonNull(delegated, "delegated");
    }

    /** 查看待确认的调用，参数应完整展示给用户。 */
    @GetMapping("/{id}")
    public PendingView find(@PathVariable("id") String id) {
        requireUser();
        ToolConfirmation confirmation = confirmations.find(id).orElseThrow(ToolConfirmationController::notFound);
        return new PendingView(confirmation.id(), confirmation.tool(), confirmation.argumentsJson(),
                confirmation.expiresAt());
    }

    /** 确认并执行。 */
    @PostMapping("/{id}/approve")
    public OutcomeView approve(@PathVariable("id") String id) {
        requireUser();
        try {
            ToolInvoker.Result result = confirmations.approve(id);
            return new OutcomeView(result.error() ? ToolConfirmationOutcome.Status.FAILED.name()
                    : ToolConfirmationOutcome.Status.SUCCEEDED.name(), result.text());
        } catch (NoSuchElementException e) {
            throw notFound();
        }
    }

    /** 拒绝。 */
    @PostMapping("/{id}/reject")
    public OutcomeView reject(@PathVariable("id") String id) {
        requireUser();
        try {
            confirmations.reject(id);
            return new OutcomeView(ToolConfirmationOutcome.Status.REJECTED.name(), "");
        } catch (NoSuchElementException e) {
            throw notFound();
        }
    }

    private void requireUser() {
        if (delegated.getAsBoolean()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "确认必须由用户本人在界面上完成");
        }
    }

    private static BizException notFound() {
        return new BizException(CommonErrorCode.NOT_FOUND, "确认已过期或已处理");
    }

    /**
     * 待确认的调用。
     *
     * @param id            确认编号
     * @param tool          工具名称
     * @param argumentsJson 参数（JSON）
     * @param expiresAt     过期时间
     */
    public record PendingView(String id, String tool, String argumentsJson, Instant expiresAt) {
    }

    /**
     * 处理结果。
     *
     * @param status 状态
     * @param text   执行结果
     */
    public record OutcomeView(String status, String text) {
    }
}
