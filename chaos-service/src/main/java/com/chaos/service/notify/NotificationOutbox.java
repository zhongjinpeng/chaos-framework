package com.chaos.service.notify;

/**
 * 可靠通知的保存端口：把通知与业务数据写入同一事务，由后台派发并按 outbox 的策略重试。
 *
 * <p>引入 {@code chaos-mq} 并设置 {@code chaos.service.notify.outbox-enabled=true} 时由框架提供实现。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface NotificationOutbox {

    /**
     * 保存一条待发送通知。
     *
     * @param notification 通知，只有一个接收方，且已带幂等键
     */
    void save(Notification notification);
}
