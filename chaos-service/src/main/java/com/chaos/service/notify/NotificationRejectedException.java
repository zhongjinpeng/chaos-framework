package com.chaos.service.notify;

/**
 * 异步通知被拒绝：同时发送的通知数与排队数都已达到上限。
 *
 * <p>通知没有发出，调用方可以稍后重试、降级为同步发送，或改用可靠发送。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class NotificationRejectedException extends NotificationException {

    /**
     * 创建异常。
     *
     * @param message 说明
     */
    public NotificationRejectedException(String message) {
        super(message, null);
    }
}
