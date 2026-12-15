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

    private static final System.Logger LOGGER = System.getLogger(LocalPushRelay.class.getName());

    private final List<Consumer<PushMessage>> subscribers = new CopyOnWriteArrayList<>();

    /**
     * 依次交给每个订阅者。某个订阅者抛异常只记录日志，不影响其他订阅者，也不抛给发布方。
     */
    @Override
    public void publish(PushMessage message) {
        for (Consumer<PushMessage> subscriber : subscribers) {
            try {
                subscriber.accept(message);
            } catch (RuntimeException ex) {
                LOGGER.log(System.Logger.Level.WARNING, "Push subscriber failed, continuing with the rest", ex);
            }
        }
    }

    @Override
    public void subscribe(Consumer<PushMessage> subscriber) {
        subscribers.add(subscriber);
    }
}
