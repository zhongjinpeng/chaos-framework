package com.chaos.redis.listener;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.util.Assert;

/**
 * 按到达顺序串行投递消息的 Redis Pub/Sub 监听容器。
 *
 * <p>Spring 默认的 {@link RedisMessageListenerContainer} 在未指定执行器时使用 {@code SimpleAsyncTaskExecutor}，
 * 每条消息新建一个线程：线程数无上限，且同一频道的消息可能乱序投递。本容器自带一个单线程、有界队列的执行器，
 * 保证同一容器内消息按到达顺序处理；队列满时阻塞订阅线程形成背压（最多等待 {@link #ENQUEUE_TIMEOUT_MILLIS}
 * 毫秒，超时丢弃并告警），执行器随容器 {@link #destroy()} 一起关闭。</p>
 *
 * <p>订阅使用另外的线程：除 Lettuce 外，其他客户端（包括 Redisson）的订阅调用在取消订阅前不会返回，
 * 若与投递共用唯一的线程，所有消息都会停在队列中。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class OrderedRedisMessageListenerContainer extends RedisMessageListenerContainer {

    /** 默认队列容量。 */
    public static final int DEFAULT_QUEUE_CAPACITY = 10_000;

    /** 队列满时订阅线程最多等待的毫秒数。 */
    static final long ENQUEUE_TIMEOUT_MILLIS = 5_000L;

    private static final long SHUTDOWN_TIMEOUT_MILLIS = 5_000L;

    private static final Logger log = LoggerFactory.getLogger(OrderedRedisMessageListenerContainer.class);

    private final ThreadPoolExecutor dispatchExecutor;

    private volatile Runnable dropListener = () -> { };

    /**
     * 使用默认队列容量创建容器。
     *
     * @param threadNamePrefix 投递线程名前缀
     */
    public OrderedRedisMessageListenerContainer(String threadNamePrefix) {
        this(threadNamePrefix, DEFAULT_QUEUE_CAPACITY);
    }

    /**
     * 创建容器。
     *
     * @param threadNamePrefix 投递线程名前缀
     * @param queueCapacity 待投递消息队列容量，必须大于 0
     */
    public OrderedRedisMessageListenerContainer(String threadNamePrefix, int queueCapacity) {
        Assert.hasText(threadNamePrefix, "threadNamePrefix must not be empty");
        Assert.isTrue(queueCapacity > 0, "queueCapacity must be greater than 0");
        this.dispatchExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), daemonThreadFactory(threadNamePrefix),
                this::blockUntilQueued);
        setTaskExecutor(this.dispatchExecutor);
        SimpleAsyncTaskExecutor subscriptionExecutor = new SimpleAsyncTaskExecutor(threadNamePrefix + "subscription-");
        subscriptionExecutor.setDaemon(true);
        setSubscriptionExecutor(subscriptionExecutor);
    }

    /**
     * 设置丢弃消息时的回调。
     *
     * <p>缓存失效这类消息丢了就会留下脏数据，调用方应在这里做兜底（例如清空本地缓存）。回调在订阅线程上执行，必须很快返回。</p>
     *
     * @param dropListener 回调，不能为 {@code null}
     */
    public void setDropListener(Runnable dropListener) {
        Assert.notNull(dropListener, "dropListener must not be null");
        this.dropListener = dropListener;
    }

    /**
     * 返回消息投递执行器（单线程、有界队列）。
     */
    public ThreadPoolExecutor getDispatchExecutor() {
        return dispatchExecutor;
    }

    @Override
    public void destroy() throws Exception {
        try {
            super.destroy();
        } finally {
            dispatchExecutor.shutdown();
            try {
                if (!dispatchExecutor.awaitTermination(SHUTDOWN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                    dispatchExecutor.shutdownNow();
                }
            } catch (InterruptedException ex) {
                dispatchExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    private void blockUntilQueued(Runnable task, ThreadPoolExecutor executor) {
        if (executor.isShutdown()) {
            log.debug("Redis listener container is shut down, dropped pending message");
            return;
        }
        // 阻塞等待而非 CallerRuns：在订阅线程直接执行会越过队列中的消息，破坏投递顺序。
        try {
            if (!executor.getQueue().offer(task, ENQUEUE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                log.warn("Redis listener dispatch queue is full for {} ms, dropped one message",
                        ENQUEUE_TIMEOUT_MILLIS);
                notifyDropped();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while waiting for Redis listener dispatch queue, dropped one message");
            notifyDropped();
        }
    }

    private void notifyDropped() {
        try {
            dropListener.run();
        } catch (RuntimeException ex) {
            log.warn("Redis listener drop callback failed", ex);
        }
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
