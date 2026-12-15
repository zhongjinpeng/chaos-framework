package com.chaos.mq.reliable;

/**
 * 出库时无法还原的 outbox 载荷占位。
 *
 * <p>载荷类可以加载但 JSON 与之不兼容（滚动发布期间新旧版本字段不一致、JSON 损坏）时，仓储仍会抢占该消息，
 * 但以该类型代替真实载荷返回。{@link ReliableMessageDispatcher} 不会发送它，而是按一次普通的发送失败处理：
 * 退避后重试（其他能读取该载荷的实例可以接手发送），超过最大重试次数后进入死信并调用
 * {@link DeadLetterMessageHandler}。outbox 表中的原始载荷不会被修改。</p>
 *
 * @param payloadType 载荷类型头，可能为 {@code null}
 * @param error 反序列化失败原因
 * @author Michael
 * @since 1.0.0
 */
public record UnreadablePayload(String payloadType, String error) {
}
