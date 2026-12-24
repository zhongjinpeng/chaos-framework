package com.chaos.mq.kafka;

import com.chaos.core.ops.OpsAuditEvent;
import com.chaos.core.ops.OpsAuditRecorder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.jspecify.annotations.Nullable;

/**
 * Kafka 消费死信运维端点 {@code /actuator/chaosMqKafkaDlt/{topic}}，默认关闭。
 *
 * @author Michael
 * @since 1.0.0
 */
@Endpoint(id = "chaosMqKafkaDlt")
public class KafkaDeadLetterEndpoint {

    private static final int DEFAULT_LIMIT = 100;

    private static final int MAX_LIMIT = 1_000;

    private final KafkaDeadLetterReplayer replayer;

    /**
     * 创建端点。
     *
     * @param replayer 死信重放器
     */
    public KafkaDeadLetterEndpoint(KafkaDeadLetterReplayer replayer) {
        this.replayer = Objects.requireNonNull(replayer, "replayer must not be null");
    }

    /**
     * 查询尚未重放的死信条数。
     *
     * @param topic 死信主题
     * @return 各分区与合计条数
     */
    @ReadOperation
    public Map<String, Object> pending(@Selector String topic) {
        Map<Integer, Long> partitions = replayer.pending(topic);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("topic", topic);
        result.put("pending", partitions.values().stream().mapToLong(Long::longValue).sum());
        result.put("partitions", partitions);
        return result;
    }

    private volatile OpsAuditRecorder auditRecorder = OpsAuditRecorder.noop();

    /**
     * 重放死信到原主题。
     *
     * @param topic 死信主题
     * @param limit 最大条数，默认 100，上限 1000
     * @return 重放条数
     */
    @WriteOperation
    public Map<String, Object> replay(@Selector String topic, @Nullable Integer limit) {
        int effectiveLimit = limit == null || limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("topic", topic);
        result.put("limit", effectiveLimit);
        int replayed = replayer.replay(topic, effectiveLimit);
        result.put("replayed", replayed);
        OpsAuditRecorder.recordQuietly(auditRecorder, OpsAuditEvent.ofCurrentRequest("chaosMqKafkaDlt", "replay",
                true, OpsAuditEvent.details("topic", topic, "limit", effectiveLimit, "replayed", replayed)));
        return result;
    }

    /**
     * 设置运维操作审计出口。
     *
     * @param auditRecorder 审计出口，为 {@code null} 时恢复为空实现
     * @return 当前端点
     * @since 4.4.0
     */
    public KafkaDeadLetterEndpoint setOpsAuditRecorder(OpsAuditRecorder auditRecorder) {
        this.auditRecorder = auditRecorder == null ? OpsAuditRecorder.noop() : auditRecorder;
        return this;
    }
}
