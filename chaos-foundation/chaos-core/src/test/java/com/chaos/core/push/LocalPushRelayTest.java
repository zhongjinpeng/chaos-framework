package com.chaos.core.push;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * 单实例推送转发测试。
 */
class LocalPushRelayTest {

    /**
     * 某个订阅者抛异常时，后面的订阅者仍要收到消息，异常也不能抛给发布方。
     */
    @Test
    void failingSubscriberShouldNotBlockOthers() {
        LocalPushRelay relay = new LocalPushRelay();
        List<PushMessage> received = new CopyOnWriteArrayList<>();
        relay.subscribe(message -> {
            throw new IllegalStateException("broken subscriber");
        });
        relay.subscribe(received::add);
        PushMessage message = new PushMessage("tenant-a", "u1", "order.paid", "{}");

        assertDoesNotThrow(() -> relay.publish(message));
        assertEquals(List.of(message), received);
    }
}
