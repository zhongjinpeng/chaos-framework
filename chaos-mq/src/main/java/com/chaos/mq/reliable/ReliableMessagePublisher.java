package com.chaos.mq.reliable;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.context.ContextHeaderSigner;

/**
 * 基于 outbox 的可靠消息发布入口。
 *
 * <p>业务事务内调用该发布器只写 outbox，不直接调用 MQ。{@link ReliableMessageDispatcher} 再异步读取 outbox
 * 并调用真实 {@link com.chaos.mq.MessagePublisher} 发送，降低本地事务和 MQ 发送之间的不一致风险。</p>
 *
 * <p>该类只实现 {@link OutboxPublisher}，不再实现 {@code MessagePublisher}，
 * 避免它顶替真实 MQ 发布器导致派发器无法发送。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReliableMessagePublisher implements OutboxPublisher {

    private final OutboxMessageRepository repository;

    private volatile ContextHeaderSigner contextHeaderSigner;

    /**
     * 创建可靠消息发布器。
     */
    public ReliableMessagePublisher(OutboxMessageRepository repository) {
        this.repository = repository;
    }

    /**
     * 设置上下文消息头签名器：发布时给消息头里的租户 / 用户签名，消费端验签通过才还原。
     *
     * @param contextHeaderSigner 签名器；为 {@code null} 时不签名
     * @return 当前发布器
     * @since 4.4.0
     */
    public ReliableMessagePublisher setContextHeaderSigner(ContextHeaderSigner contextHeaderSigner) {
        this.contextHeaderSigner = contextHeaderSigner;
        return this;
    }

    /**
     * 保存待发送消息到 outbox，并合并当前请求的 trace 头；配置了签名器时在此刻（业务线程，上下文仍在）签名。
     */
    @Override
    public void publish(MessageEnvelope<?> message) {
        MessageEnvelope<?> traced = message.withTraceHeaders();
        ContextHeaderSigner signer = contextHeaderSigner;
        repository.save(ReliableMessage.pending(signer == null ? traced : signer.sign(traced)));
    }
}
