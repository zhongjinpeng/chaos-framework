package com.chaos.service.notify;

import com.chaos.core.annotation.Beta;

/**
 * 通知渠道。注册为 Spring Bean 后由 {@link NotificationService} 按 {@link #name()} 路由。
 *
 * <p>短信、企业微信、钉钉等与服务商绑定的渠道由业务实现本接口。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface NotificationChannel {

    /**
     * 渠道名，与 {@link Notification#channel()} 对应。
     *
     * @return 渠道名
     */
    String name();

    /**
     * 发送通知。
     *
     * @param notification 通知
     * @throws NotificationException 发送失败
     */
    void send(Notification notification);
}
