package com.chaos.service.notify;

/**
 * 通知发送失败。
 *
 * @author Michael
 * @since 1.0.0
 */
public class NotificationException extends RuntimeException {

    /**
     * 创建异常。
     *
     * @param message 说明
     * @param cause 原因，可为 {@code null}
     */
    public NotificationException(String message, Throwable cause) {
        super(message, cause);
    }
}
