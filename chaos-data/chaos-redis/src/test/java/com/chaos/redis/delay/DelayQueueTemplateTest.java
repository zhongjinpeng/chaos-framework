package com.chaos.redis.delay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.redis.key.RedisKeyPrefix;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RDelayedQueue;
import org.redisson.api.RKeys;
import org.redisson.api.RQueue;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.ByteArrayCodec;
import org.redisson.client.codec.StringCodec;
import org.redisson.codec.SerializationCodec;

/**
 * 延迟队列模板单元测试（Lua 语义由 {@code RedisInfrastructureIT} 在真实 Redis 上验证）。
 */
@SuppressWarnings({"unchecked", "deprecation"})
class DelayQueueTemplateTest {

    private static final List<Object> KEYS = List.of(
            "app:chaos:delay:{orders}:due",
            "app:chaos:delay:{orders}:processing",
            "app:chaos:delay:{orders}:payloads",
            "app:chaos:delay:{orders}:attempts");

    private final RedissonClient client = mock(RedissonClient.class);

    private final RScript script = mock(RScript.class);

    private final RKeys keys = mock(RKeys.class);

    private DelayQueueTemplate template;

    /**
     * 初始化 mock。
     */
    @BeforeEach
    void setUp() {
        when(client.getScript(ByteArrayCodec.INSTANCE)).thenReturn(script);
        when(client.getKeys()).thenReturn(keys);
        template = new DelayQueueTemplate(client, RedisKeyPrefix.of("app"), StringCodec.INSTANCE, Duration.ofMillis(5));
    }

    /**
     * 投递写入到期集合与消息内容，到期时间由 Redis 服务端时间计算，不创建任何 RDelayedQueue 转移任务。
     */
    @Test
    void offerShouldWriteThroughScriptWithoutDelayedQueue() {
        template.offer("orders", "order-1", Duration.ofSeconds(5));

        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(script).eval(eq("app:chaos:delay:{orders}:due"), eq(RScript.Mode.READ_WRITE),
                eq(DelayQueueTemplate.OFFER_SCRIPT), eq(RScript.ReturnType.LONG),
                eq(List.of("app:chaos:delay:{orders}:due", "app:chaos:delay:{orders}:payloads")),
                args.capture(), args.capture(), args.capture());
        assertThat(text(args.getAllValues().get(1))).isEqualTo("order-1");
        assertThat(text(args.getAllValues().get(2))).isEqualTo("5000");
        verify(client, never()).getDelayedQueue(any());
    }

    /**
     * 只消费、从未投递的实例也能直接从 Redis 取到到期元素；确认时携带投递次数防止误删被重投的消息。
     */
    @Test
    void pollShouldReserveWithVisibilityTimeoutAndAck() {
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RESERVE_SCRIPT),
                eq(RScript.ReturnType.LIST), eq(KEYS), any()))
                .thenReturn(List.of(bytes("id-1"), bytes("order-1"), bytes("2")));
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.ACK_SCRIPT),
                eq(RScript.ReturnType.LONG), eq(KEYS), any(), any())).thenReturn(1L);

        Optional<DelayedMessage<String>> message = template.poll("orders", Duration.ofSeconds(30));

        assertThat(message).hasValueSatisfying(value -> {
            assertThat(value.id()).isEqualTo("id-1");
            assertThat(value.value()).isEqualTo("order-1");
            assertThat(value.deliveryCount()).isEqualTo(2);
        });
        ArgumentCaptor<Object> visibility = ArgumentCaptor.forClass(Object.class);
        verify(script).eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RESERVE_SCRIPT),
                eq(RScript.ReturnType.LIST), eq(KEYS), visibility.capture());
        assertThat(text(visibility.getValue())).isEqualTo("30000");

        assertThat(template.ack(message.orElseThrow())).isTrue();
        ArgumentCaptor<Object> ackArgs = ArgumentCaptor.forClass(Object.class);
        verify(script).eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.ACK_SCRIPT),
                eq(RScript.ReturnType.LONG), eq(KEYS), ackArgs.capture(), ackArgs.capture());
        assertThat(text(ackArgs.getAllValues().get(0))).isEqualTo("id-1");
        assertThat(text(ackArgs.getAllValues().get(1))).isEqualTo("2");
    }

    /**
     * 旧 API {@code take(queue)} 以零可见性超时取出，即取出即删除。
     */
    @Test
    void legacyTakeShouldAutoAck() throws InterruptedException {
        List<Object> visibilities = new ArrayList<>();
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RESERVE_SCRIPT),
                eq(RScript.ReturnType.LIST), eq(KEYS), any()))
                .thenAnswer(invocation -> {
                    visibilities.add(text(invocation.getArgument(5)));
                    return visibilities.size() == 1
                            ? List.of()
                            : List.of(bytes("id-1"), bytes("order-1"), bytes("1"));
                });

        String value = template.take("orders");

        assertThat(value).isEqualTo("order-1");
        assertThat(visibilities).containsOnly("0").hasSize(2);
    }

    /**
     * 没有到期元素时非阻塞取出返回空；遇到孤儿 id 时立即重试。
     */
    @Test
    void pollShouldReturnEmptyWhenNothingDue() {
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RESERVE_SCRIPT),
                eq(RScript.ReturnType.LIST), eq(KEYS), any()))
                .thenReturn(List.of(bytes(""), bytes(""), bytes("0")))
                .thenReturn(List.of(bytes(""), bytes(""), bytes("1500")));

        assertThat(template.<String>poll("orders", Duration.ofSeconds(1))).isEmpty();
    }

    /**
     * 重试把消息按延迟放回到期集合，可见性超时等参数非法时拒绝。
     */
    @Test
    void retryShouldRequeueWithDelay() {
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RETRY_SCRIPT),
                eq(RScript.ReturnType.LONG), eq(KEYS), any(), any(), any())).thenReturn(0L);
        DelayedMessage<String> message = new DelayedMessage<>("orders", "id-1", "order-1", 3);

        assertThat(template.retry(message, Duration.ofSeconds(2))).isFalse();
        assertThatThrownBy(() -> template.retry(message, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.poll("orders", Duration.ofMillis(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DelayQueueTemplate(client, null, null, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 升级前 RDelayedQueue 留下的数据：启用旧转移任务并优先消费旧就绪列表，清空后停止。
     */
    @Test
    void shouldDrainLegacyDelayedQueueData() {
        RQueue<Object> legacyReady = mock(RQueue.class);
        RDelayedQueue<Object> legacyDelayed = mock(RDelayedQueue.class);
        when(client.getDelayedQueue(any())).thenReturn(legacyDelayed);
        when(client.getQueue("app:orders")).thenReturn(legacyReady);
        when(keys.countExists("app:orders", "redisson_delay_queue_timeout:{app:orders}")).thenReturn(2L, 0L);
        when(legacyReady.poll()).thenReturn("legacy-1", (Object) null);
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RESERVE_SCRIPT),
                eq(RScript.ReturnType.LIST), anyList(), any())).thenReturn(List.of());

        Optional<DelayedMessage<String>> legacy = template.poll("orders", Duration.ofSeconds(30));

        assertThat(legacy).hasValueSatisfying(message -> {
            assertThat(message.legacy()).isTrue();
            assertThat(message.value()).isEqualTo("legacy-1");
        });
        assertThat(template.ack(legacy.orElseThrow())).isTrue();
        verify(client).getDelayedQueue(any());

        assertThat(template.<String>poll("orders", Duration.ofSeconds(30))).isEmpty();
        verify(legacyDelayed).destroy();
    }

    private static final List<Object> ALL_KEYS = List.of(
            "app:chaos:delay:{orders}:due",
            "app:chaos:delay:{orders}:processing",
            "app:chaos:delay:{orders}:payloads",
            "app:chaos:delay:{orders}:attempts",
            "app:chaos:delay:{orders}:dead",
            "app:chaos:delay:{orders}:dead-payloads",
            "app:chaos:delay:{orders}:dead-reasons");

    /**
     * 内容无法解码的消息连同原始字节移入死信，继续取下一条，不抛出异常也不丢失。
     */
    @Test
    void undecodablePayloadShouldMoveToDeadLettersAndNotBlockTheQueue() {
        template = new DelayQueueTemplate(client, RedisKeyPrefix.of("app"),
                new SerializationCodec(), Duration.ofMillis(5));
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RESERVE_SCRIPT),
                eq(RScript.ReturnType.LIST), eq(KEYS), any()))
                .thenReturn(List.of(bytes("id-1"), bytes("not-java-serialized"), bytes("1")))
                .thenReturn(List.of());

        assertThat(template.<String>poll("orders", Duration.ofSeconds(30))).isEmpty();

        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(script).eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.DEAD_LETTER_SCRIPT),
                eq(RScript.ReturnType.LONG), eq(ALL_KEYS), args.capture(), args.capture(), args.capture(),
                args.capture(), args.capture());
        assertThat(args.getAllValues().stream().map(DelayQueueTemplateTest::text).toList())
                .startsWith("id-1", "1", "not-java-serialized").endsWith("1");
    }

    /**
     * 取出即删除模式下消息已从队列移除，移入死信时不能再校验投递次数。
     */
    @Test
    void undecodablePayloadInAutoAckModeShouldSkipAttemptCheck() {
        template = new DelayQueueTemplate(client, RedisKeyPrefix.of("app"),
                new SerializationCodec(), Duration.ofMillis(5));
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.RESERVE_SCRIPT),
                eq(RScript.ReturnType.LIST), eq(KEYS), any()))
                .thenReturn(List.of(bytes("id-1"), bytes("bad"), bytes("1"))).thenReturn(List.of());

        assertThat(template.<String>poll("orders", Duration.ZERO)).isEmpty();

        ArgumentCaptor<Object> verifyAttempt = ArgumentCaptor.forClass(Object.class);
        verify(script).eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.DEAD_LETTER_SCRIPT),
                eq(RScript.ReturnType.LONG), eq(ALL_KEYS), any(), any(), any(), any(), verifyAttempt.capture());
        assertThat(text(verifyAttempt.getValue())).isEqualTo("0");
    }

    /**
     * 死信查询、重放与删除。
     */
    @Test
    void deadLettersShouldBeListedReplayedAndDeleted() {
        when(script.eval(anyString(), eq(RScript.Mode.READ_ONLY), eq(DelayQueueTemplate.DEAD_LETTER_LIST_SCRIPT),
                eq(RScript.ReturnType.LIST), eq(ALL_KEYS), any(), any()))
                .thenReturn(List.of(bytes("id-1"), bytes("1766300000000"), bytes("boom")));
        when(script.eval(anyString(), eq(RScript.Mode.READ_WRITE), eq(DelayQueueTemplate.DEAD_LETTER_REPLAY_SCRIPT),
                eq(RScript.ReturnType.LONG), eq(ALL_KEYS), any(), any())).thenReturn(1L);

        assertThat(template.deadLetters("orders", 0, 10)).singleElement().satisfies(dead -> {
            assertThat(dead.id()).isEqualTo("id-1");
            assertThat(dead.reason()).isEqualTo("boom");
            assertThat(dead.deadAt().toEpochMilli()).isEqualTo(1766300000000L);
        });
        assertThat(template.replayDeadLetter("orders", "id-1", Duration.ZERO)).isTrue();
        assertThat(template.deleteDeadLetter("orders", "id-1")).isFalse();
        assertThatThrownBy(() -> template.replayDeadLetter("orders", " ", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(Object value) {
        return new String((byte[]) value, StandardCharsets.UTF_8);
    }
}
