package com.chaos.web.reactive.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushMessage;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;

/**
 * WebFlux SSE 连接登记表与 Servlet 栈一致性的测试：有界缓冲丢弃计数、心跳合并、顺序与槽位释放。
 */
class ReactiveSseConnectionRegistryTest {

    private final LocalPushRelay relay = new LocalPushRelay();

    private final AtomicInteger queueFullDrops = new AtomicInteger();

    private final ChaosMetrics metrics = (name, tags) -> {
        if (ChaosMeterNames.PUSH_DROPPED.equals(name)
                && List.of(tags).equals(List.of(ChaosMeterNames.TAG_REASON, "queue-full"))) {
            queueFullDrops.incrementAndGet();
        }
    };

    /**
     * 慢客户端缓冲写满后丢弃新消息并计入 chaos.push.dropped（reason=queue-full），连接保留；
     * 客户端恢复读取后按入队顺序收到缓冲内的消息。
     */
    @Test
    void shouldDropAndCountMessagesForSlowClientWithoutClosingConnection() {
        ReactiveSseConnectionRegistry registry = registry(Duration.ofMinutes(1));
        RecordingSubscriber subscriber = new RecordingSubscriber(1);
        registry.connect("t", "slow", Flux.empty()).subscribe(subscriber);

        int published = ReactiveSseConnectionRegistry.BUFFER_SIZE * 4;
        for (int i = 0; i < published; i++) {
            relay.publish(new PushMessage("id-" + i, "t", "slow", "e", String.valueOf(i)));
        }

        assertThat(queueFullDrops.get()).isPositive();
        assertThat(registry.connectionCount()).isEqualTo(1);
        assertThat(subscriber.terminated).isFalse();

        subscriber.request(Long.MAX_VALUE);
        List<String> data = subscriber.events.stream()
                .filter(event -> event.data() != null).map(ServerSentEvent::data).toList();
        assertThat(data).hasSize(published - queueFullDrops.get());
        for (int i = 0; i < data.size(); i++) {
            assertThat(data.get(i)).isEqualTo(String.valueOf(i));
        }
        subscriber.dispose();
        assertThat(registry.connectionCount()).isZero();
    }

    /**
     * 慢客户端期间心跳按连接合并，不会在连接上堆积大量心跳。
     */
    @Test
    void shouldCoalesceHeartbeatsForSlowClient() throws InterruptedException {
        ReactiveSseConnectionRegistry registry = registry(Duration.ofMillis(5));
        RecordingSubscriber subscriber = new RecordingSubscriber(1);
        registry.connect("t", "u", Flux.empty()).subscribe(subscriber);
        TimeUnit.MILLISECONDS.sleep(300);

        int before = subscriber.events.size();
        subscriber.request(100);
        long heartbeats = subscriber.events.stream().skip(before)
                .filter(event -> "heartbeat".equals(event.comment())).count();

        assertThat(heartbeats).isLessThanOrEqualTo(2);
        subscriber.dispose();
        assertThat(registry.connectionCount()).isZero();
    }

    /**
     * 补发流为 null 时按无补发处理；补发流出错时结束连接。两种情况都不能泄漏连接槽位。
     */
    @Test
    void shouldNotLeakSlotWhenMissedPublisherIsNullOrFails() {
        ReactiveSseConnectionRegistry registry = registry(Duration.ofMinutes(1));
        RecordingSubscriber nullMissed = new RecordingSubscriber(Long.MAX_VALUE);
        registry.connect("t", "u", null).subscribe(nullMissed);
        relay.publish(new PushMessage("m1", "t", "u", "e", "live"));
        assertThat(nullMissed.events).extracting(ServerSentEvent::data).contains("live");
        nullMissed.dispose();
        assertThat(registry.connectionCount()).isZero();

        RecordingSubscriber failing = new RecordingSubscriber(Long.MAX_VALUE);
        registry.connect("t", "u", Flux.error(new IllegalStateException("replay store down"))).subscribe(failing);
        assertThat(failing.terminated).isTrue();
        assertThat(registry.connectionCount()).isZero();
    }

    private ReactiveSseConnectionRegistry registry(Duration heartbeat) {
        return new ReactiveSseConnectionRegistry(relay, Duration.ofMinutes(1), heartbeat, 5, 10, metrics);
    }

    private static final class RecordingSubscriber extends BaseSubscriber<ServerSentEvent<String>> {

        private final List<ServerSentEvent<String>> events = new CopyOnWriteArrayList<>();

        private final long initialRequest;

        private volatile boolean terminated;

        private RecordingSubscriber(long initialRequest) {
            this.initialRequest = initialRequest;
        }

        @Override
        protected void hookOnSubscribe(Subscription subscription) {
            request(initialRequest);
        }

        @Override
        protected void hookOnNext(ServerSentEvent<String> value) {
            events.add(value);
        }

        @Override
        protected void hookOnComplete() {
            terminated = true;
        }

        @Override
        protected void hookOnError(Throwable throwable) {
            terminated = true;
        }
    }
}
