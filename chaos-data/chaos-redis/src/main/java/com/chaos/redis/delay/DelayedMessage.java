package com.chaos.redis.delay;

import java.util.Objects;

/**
 * 从延迟队列取出的一条消息。
 *
 * <p>通过 {@link DelayQueueTemplate#poll(String, java.time.Duration)} 或
 * {@link DelayQueueTemplate#take(String, java.time.Duration)} 取出的消息处于“处理中”状态，处理成功后必须调用
 * {@link DelayQueueTemplate#ack(DelayedMessage)} 确认；可见性超时前未确认的消息会重新投递给任意消费者。
 * {@link #deliveryCount()} 从 1 开始，大于 1 表示重投，业务可据此做幂等或放弃处理。</p>
 *
 * @param queueName 队列名（不含 key 前缀）
 * @param id 消息 id；从升级前遗留的 Redisson 就绪队列中取出的消息为 {@code null}，这类消息取出即删除，无需确认
 * @param value 消息内容
 * @param deliveryCount 投递次数
 * @param <T> 消息类型
 * @author Michael
 * @since 1.0.0
 */
public record DelayedMessage<T>(String queueName, String id, T value, int deliveryCount) {

    /**
     * 校验必填字段。
     */
    public DelayedMessage {
        Objects.requireNonNull(queueName, "queueName must not be null");
    }

    /**
     * 是否为升级前遗留数据（取出即删除，确认无效果）。
     */
    public boolean legacy() {
        return id == null;
    }
}
