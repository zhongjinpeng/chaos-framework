package com.chaos.redis.delay;

import java.time.Instant;

/**
 * 延迟队列死信摘要。
 *
 * @param queueName 队列名
 * @param id 消息 ID，用于重放或删除
 * @param deadAt 进入死信的时间（Redis 服务端时间）
 * @param reason 原因
 * @author Michael
 * @since 4.4.0
 */
public record DelayQueueDeadLetter(String queueName, String id, Instant deadAt, String reason) {
}
