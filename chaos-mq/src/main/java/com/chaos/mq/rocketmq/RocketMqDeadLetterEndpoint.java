package com.chaos.mq.rocketmq;

import com.chaos.core.context.RequestContext;
import com.chaos.core.ops.OpsAuditEvent;
import com.chaos.core.ops.OpsAuditRecorder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;

/**
 * RocketMQ 消费死信运维端点 {@code /actuator/chaosMqRocketDlq/{consumerGroup}}，默认关闭。
 *
 * <p>与 Kafka 的 {@code chaosMqKafkaDlt} 对应：读操作返回消费组死信队列的待重放条数和消息摘要，写操作把死信重发到原 topic。
 * 重放会让消息被再次消费，每次调用都会打一条 WARN 日志（含操作人与结果）；只应在内部管理端口暴露并单独授权。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Endpoint(id = "chaosMqRocketDlq")
public class RocketMqDeadLetterEndpoint {

    private static final Logger log = LoggerFactory.getLogger(RocketMqDeadLetterEndpoint.class);

    private static final int DEFAULT_PEEK = 20;

    private static final int MAX_PEEK = 200;

    private static final int DEFAULT_LIMIT = 100;

    private static final int MAX_LIMIT = 1_000;

    private final RocketMqDeadLetterReplayer replayer;

    /**
     * 创建端点。
     *
     * @param replayer 死信重放器
     */
    public RocketMqDeadLetterEndpoint(RocketMqDeadLetterReplayer replayer) {
        this.replayer = Objects.requireNonNull(replayer, "replayer must not be null");
    }

    /**
     * 查看消费组尚未重放的死信。
     *
     * @param consumerGroup 产生死信的消费组
     * @param limit 返回的消息摘要条数，默认 20，上限 200
     * @return 各队列与合计的待重放条数，以及消息摘要
     */
    @ReadOperation
    public Map<String, Object> pending(@Selector String consumerGroup, @Nullable Integer limit) {
        int effectiveLimit = limit == null || limit <= 0 ? DEFAULT_PEEK : Math.min(limit, MAX_PEEK);
        Map<String, Long> queues = replayer.pending(consumerGroup);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("consumerGroup", consumerGroup);
        result.put("pending", queues.values().stream().mapToLong(Long::longValue).sum());
        result.put("queues", queues);
        result.put("items", replayer.peek(consumerGroup, effectiveLimit));
        return result;
    }

    private volatile OpsAuditRecorder auditRecorder = OpsAuditRecorder.noop();

    /**
     * 重放死信到原 topic。
     *
     * @param consumerGroup 产生死信的消费组
     * @param limit 最大条数，默认 100，上限 1000
     * @return 重放条数
     */
    @WriteOperation
    public Map<String, Object> replay(@Selector String consumerGroup, @Nullable Integer limit) {
        int effectiveLimit = limit == null || limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        int replayed = replayer.replay(consumerGroup, effectiveLimit);
        String userId = RequestContext.userId();
        log.warn("Ops endpoint chaosMqRocketDlq replayed dead letters: consumerGroup={}, limit={}, replayed={}, "
                + "operator={}", consumerGroup, effectiveLimit, replayed,
                userId == null || userId.isBlank() ? "unknown" : userId);
        audit("replay", true, "consumerGroup", consumerGroup, "limit", effectiveLimit, "replayed", replayed);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("consumerGroup", consumerGroup);
        result.put("limit", effectiveLimit);
        result.put("replayed", replayed);
        return result;
    }

    /**
     * 设置运维操作审计出口；未设置时只保留 WARN 日志。
     *
     * @param auditRecorder 审计出口，为 {@code null} 时恢复为空实现
     * @return 当前端点
     * @since 4.4.0
     */
    public RocketMqDeadLetterEndpoint setOpsAuditRecorder(OpsAuditRecorder auditRecorder) {
        this.auditRecorder = auditRecorder == null ? OpsAuditRecorder.noop() : auditRecorder;
        return this;
    }

    private void audit(String action, boolean accepted, Object... keyValues) {
        OpsAuditRecorder.recordQuietly(auditRecorder,
                OpsAuditEvent.ofCurrentRequest("chaosMqRocketDlq", action, accepted, OpsAuditEvent.details(keyValues)));
    }
}
