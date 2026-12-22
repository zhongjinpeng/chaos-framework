package com.chaos.mq.inbox;

import java.time.Instant;

/**
 * 消费端 Inbox 存储端口：记录“某消费组已处理某条消息”，必须与业务数据写在同一个数据库事务里。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface InboxRepository {

    /**
     * 在当前事务中登记消息。
     *
     * <p>同一条消息正被另一个未提交的事务处理时，实现必须等待该事务结束：对方提交则返回 {@code false}，
     * 对方回滚则由本事务登记成功。</p>
     *
     * @param consumerGroup 消费组
     * @param topic 主题
     * @param messageId 消息 ID
     * @param processedAt 处理时间，用于过期清理
     * @return 首次登记返回 {@code true}；已经处理过返回 {@code false}
     */
    boolean register(String consumerGroup, String topic, String messageId, Instant processedAt);

    /**
     * 删除早于指定时间的登记记录。
     *
     * @param processedBefore 截止时间（不含）
     * @param limit 单批最大删除条数
     * @return 删除条数
     */
    int deleteBefore(Instant processedBefore, int limit);
}
