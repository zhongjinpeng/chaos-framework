package com.chaos.mq;

/**
 * 框架统一的消息头名称。
 *
 * <p>Kafka、RocketMQ 等适配器必须使用同一套消息头，消费端才能用一致的方式还原消息 ID、标签和上下文。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class MessageHeaders {

    /**
     * 框架消息 ID，消费端幂等以该值为准。
     */
    public static final String MESSAGE_ID = "message-id";

    /**
     * 消息标签。
     */
    public static final String MESSAGE_TAG = "message-tag";

    /**
     * 消息载荷的原始 Java 类型全限定名，供 Outbox 出库或下游按需还原强类型对象。
     */
    public static final String PAYLOAD_TYPE = "chaos-payload-type";

    /**
     * 顺序键（如订单号）：同一顺序键的消息投递到同一分区 / 队列，以保持分区内顺序。
     *
     * <p>Kafka 适配器用作 record key（未设置时为 messageId），RocketMQ 适配器用作 {@code syncSendOrderly} 的 hashKey。
     * JDBC outbox 表存在 {@code ordering_key} 列时，同键消息按写入顺序逐条派发（前一条未结束时后一条等待，进入死信后放行）；
     * 没有该列时 Outbox 某条消息进入重试，同键的后续消息不会等待它，严格顺序需消费端按版本号等方式兜底。</p>
     */
    public static final String ORDERING_KEY = "chaos-ordering-key";

    /**
     * 死信重放的目标消费组；存在时其他消费组跳过该消息。
     */
    public static final String REPLAY_TARGET_GROUP = "chaos-replay-target-group";

    /**
     * 上下文消息头签名：发布端对消息 ID、topic、租户、用户做 HMAC-SHA256 签名，消费端验签通过才还原租户 / 用户。
     *
     * @since 4.4.0
     */
    public static final String CONTEXT_SIGNATURE = "chaos-context-signature";

    private MessageHeaders() {
    }
}
