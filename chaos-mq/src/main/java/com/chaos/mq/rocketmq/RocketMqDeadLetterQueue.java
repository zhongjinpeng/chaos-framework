package com.chaos.mq.rocketmq;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;

/**
 * RocketMQ 死信队列访问端口：{@link RocketMqDeadLetterReplayer} 通过它读取死信、保存重放进度并重发消息。
 *
 * <p>默认实现 {@link ClientRocketMqDeadLetterQueue} 基于 rocketmq-client；抽成接口是为了让重放逻辑可以脱离 broker 测试，
 * 也便于接入云厂商的管控 API。每次查询或重放创建一个实例，用完关闭。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public interface RocketMqDeadLetterQueue extends AutoCloseable {

    /**
     * 列出死信 topic 的全部队列。
     *
     * @param deadLetterTopic 死信 topic（{@code %DLQ%消费组}）
     * @return 队列；topic 不存在（该消费组还没有产生过死信）时返回空集合
     */
    Collection<MessageQueue> queues(String deadLetterTopic);

    /**
     * 队列中最早一条消息的位点。
     *
     * @param queue 队列
     * @return 最小位点
     */
    long minOffset(MessageQueue queue);

    /**
     * 队列的下一条写入位点。
     *
     * @param queue 队列
     * @return 最大位点
     */
    long maxOffset(MessageQueue queue);

    /**
     * 重放消费组已确认的位点。
     *
     * @param queue 队列
     * @return 已提交位点；尚未提交过时返回负数
     */
    long committedOffset(MessageQueue queue);

    /**
     * 从指定位点拉取消息。
     *
     * @param queue 队列
     * @param offset 起始位点
     * @param maxCount 最多拉取条数
     * @return 按位点升序的消息；没有更多消息时返回空列表
     */
    List<MessageExt> pull(MessageQueue queue, long offset, int maxCount);

    /**
     * 保存重放进度。
     *
     * @param offsets 队列到下一条待重放位点
     */
    void commit(Map<MessageQueue, Long> offsets);

    /**
     * 同步发送消息，broker 未确认写入时抛出异常。
     *
     * @param message 待发送消息
     */
    void send(Message message);

    /**
     * 释放客户端资源。
     */
    @Override
    void close();
}
