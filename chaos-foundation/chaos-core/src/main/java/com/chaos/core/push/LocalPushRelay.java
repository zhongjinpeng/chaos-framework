package com.chaos.core.push;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 单实例推送转发：直接交给本进程的订阅者。多实例部署时连接在其他实例上的用户收不到消息。
 *
 * @author Michael
 * @since 1.0.0
 */
public class LocalPushRelay implements PushRelay {

    private final List<Consumer<PushMessage>> subscribers = new CopyOnWriteArrayList<>();

    @Override
    public void publish(PushMessage message) {
        subscribers.forEach(subscriber -> subscriber.accept(message));
    }

    @Override
    public void subscribe(Consumer<PushMessage> subscriber) {
        subscribers.add(subscriber);
    }
}
