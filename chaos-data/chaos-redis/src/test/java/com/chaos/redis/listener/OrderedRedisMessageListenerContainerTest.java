package com.chaos.redis.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.SubscriptionListener;
import org.springframework.data.redis.listener.ChannelTopic;

/**
 * 有序 Redis 监听容器测试。
 */
class OrderedRedisMessageListenerContainerTest {

    /**
     * 投递执行器必须单线程、按提交顺序执行，且随容器 destroy 关闭。
     */
    @Test
    void shouldDispatchInOrderOnSingleThreadAndShutDownOnDestroy() throws Exception {
        OrderedRedisMessageListenerContainer container = new OrderedRedisMessageListenerContainer("test-relay-", 4);
        ThreadPoolExecutor executor = container.getDispatchExecutor();
        List<Integer> seen = new CopyOnWriteArrayList<>();
        List<String> threads = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(50);
        for (int i = 0; i < 50; i++) {
            int value = i;
            // 队列容量只有 4：超出时调用线程阻塞等待，而不是越过队列直接执行。
            executor.execute(() -> {
                seen.add(value);
                threads.add(Thread.currentThread().getName());
                done.countDown();
            });
        }
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(seen).containsExactlyElementsOf(IntStream.range(0, 50).boxed().toList());
        assertThat(threads).allMatch(name -> name.equals("test-relay-1"));
        assertThat(executor.getMaximumPoolSize()).isEqualTo(1);

        container.destroy();
        assertThat(executor.isShutdown()).isTrue();
    }

    /**
     * Redisson 的订阅调用在取消订阅前不返回，不能占用唯一的投递线程。
     */
    @Test
    void shouldDeliverWhileSubscribeCallIsBlocking() throws Exception {
        byte[] channel = "relay".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        CountDownLatch unsubscribed = new CountDownLatch(1);
        RedisConnection connection = mock(RedisConnection.class);
        doAnswer(call -> {
            org.springframework.data.redis.connection.MessageListener listener = call.getArgument(0);
            ((SubscriptionListener) listener).onChannelSubscribed(channel, 1);
            listener.onMessage(new DefaultMessage(channel, new byte[] {1}), null);
            unsubscribed.await(10, TimeUnit.SECONDS);
            return null;
        }).when(connection).subscribe(any(), any(byte[][].class));
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        when(connectionFactory.getConnection()).thenReturn(connection);

        OrderedRedisMessageListenerContainer container = new OrderedRedisMessageListenerContainer("test-blocking-");
        CountDownLatch received = new CountDownLatch(1);
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener((message, pattern) -> received.countDown(), ChannelTopic.of("relay"));
        container.afterPropertiesSet();
        container.start();
        try {
            assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            unsubscribed.countDown();
            container.destroy();
        }
    }

    /**
     * 消息被丢弃时必须通知回调，缓存失效容器靠它清空本地缓存，避免留下脏数据。
     */
    @Test
    void shouldNotifyDropListenerWhenMessageIsDropped() throws Exception {
        OrderedRedisMessageListenerContainer container = new OrderedRedisMessageListenerContainer("test-drop-", 1);
        java.util.concurrent.atomic.AtomicInteger drops = new java.util.concurrent.atomic.AtomicInteger();
        container.setDropListener(drops::incrementAndGet);
        ThreadPoolExecutor executor = container.getDispatchExecutor();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        executor.execute(() -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        executor.execute(() -> { });

        // 队列已满：让订阅线程处于中断状态，入队等待立即失败，消息被丢弃。
        Thread.currentThread().interrupt();
        try {
            executor.execute(() -> { });
        } finally {
            Thread.interrupted();
        }

        assertThat(drops.get()).isEqualTo(1);
        release.countDown();
        container.destroy();
    }

    /**
     * 参数校验。
     */
    @Test
    void shouldRejectInvalidArguments() {
        assertThatThrownBy(() -> new OrderedRedisMessageListenerContainer(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OrderedRedisMessageListenerContainer("p-", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
