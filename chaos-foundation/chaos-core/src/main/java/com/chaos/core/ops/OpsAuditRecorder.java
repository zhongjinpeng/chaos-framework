package com.chaos.core.ops;

/**
 * 运维操作审计的出口。
 *
 * <p>运维端点（outbox 死信、流程与 Saga、文件任务、RocketMQ 死信等）在执行写操作后调用它；端点所在模块不依赖审计模块，
 * 由装配层把它接到审计事件发布器上。没有注册实现时使用 {@link #noop()}，端点自身的 WARN 日志仍然保留。
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface OpsAuditRecorder {

    /**
     * 记录一次运维操作。
     *
     * @param event 审计记录
     */
    void record(OpsAuditEvent event);

    /**
     * 不做任何事的实现。
     *
     * @return 空实现
     */
    static OpsAuditRecorder noop() {
        return event -> {
        };
    }

    /**
     * 记录一次运维操作，记录失败不影响运维操作本身。
     *
     * <p>运维操作此时已经执行完毕，审计出口故障（例如审计库不可用）不应让调用方误以为操作没有发生。
     *
     * @param recorder 审计出口，为 {@code null} 时不记录
     * @param event 审计记录
     */
    static void recordQuietly(OpsAuditRecorder recorder, OpsAuditEvent event) {
        if (recorder == null || event == null) {
            return;
        }
        try {
            recorder.record(event);
        } catch (RuntimeException ex) {
            System.getLogger(OpsAuditRecorder.class.getName()).log(
                    System.Logger.Level.ERROR,
                    "Failed to record ops audit event: endpoint=" + event.endpoint() + ", action=" + event.action()
                            + ", operator=" + event.operator(),
                    ex);
        }
    }
}
