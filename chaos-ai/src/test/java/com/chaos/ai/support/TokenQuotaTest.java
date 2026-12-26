package com.chaos.ai.support;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.testing.RecordingListener;
import com.chaos.ai.testing.StubChatModel;
import com.chaos.core.context.RequestContext;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.FinishReason;
import com.chaos.ai.TokenUsage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TokenQuotaTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T02:00:00Z"));
    private final InMemoryTokenUsageStore store = new InMemoryTokenUsageStore(clock);

    @AfterEach
    void clearContext() {
        RequestContext.clear();
    }

    private TokenQuota quota(Long tenantLimit, Long userLimit) {
        return new TokenQuota(store, tenantLimit, userLimit, "chaos:ai:quota:", clock, SHANGHAI);
    }

    @Test
    void callsShouldBeRejectedOnceTenantQuotaIsUsedUp() {
        RequestContext.setTenantId("t1");
        StubChatModel stub = new StubChatModel("m").thenReply("a").thenReply("b").thenReply("c");
        QuotaChatModel model = new QuotaChatModel(stub, quota(30L, null));

        model.chat(ChatRequest.of("1"));
        model.chat(ChatRequest.of("2"));

        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).isEqualTo(30);
        assertThatThrownBy(() -> model.chat(ChatRequest.of("3")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_QUOTA_RATE_LIMITED);
                    assertThat(e.retryable()).isFalse();
                });
        assertThat(stub.requests).hasSize(2);
    }

    @Test
    void quotaShouldResetOnTheNextDayInConfiguredZone() {
        RequestContext.setUserId("u1");
        StubChatModel stub = new StubChatModel("m").thenReply("a").thenReply("b");
        QuotaChatModel model = new QuotaChatModel(stub, quota(null, 15L));
        model.chat(ChatRequest.of("1"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("2"))).isInstanceOf(AiException.class);

        // 上海时间 2026-12-11 00:30
        clock.set(Instant.parse("2026-12-10T16:30:00Z"));

        assertThatCode(() -> model.chat(ChatRequest.of("2"))).doesNotThrowAnyException();
    }

    @Test
    void limitsMayDifferPerTenantAndChangeAtRuntime() {
        Map<String, TokenQuotaLimits.Limits> limits = new HashMap<>(Map.of("t1",
                new TokenQuotaLimits.Limits(15L, null)));
        TokenQuota quota = new TokenQuota(store, tenant -> limits.getOrDefault(tenant,
                new TokenQuotaLimits.Limits(100L, 50L)), "chaos:ai:quota:", clock, SHANGHAI);
        QuotaChatModel model = new QuotaChatModel(new StubChatModel("m").thenReply("a").thenReply("b")
                .thenReply("c"), quota);
        RequestContext.setTenantId("t1");
        RequestContext.setUserId("u1");
        model.chat(ChatRequest.of("1"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("2"))).isInstanceOf(AiException.class);

        limits.put("t1", new TokenQuotaLimits.Limits(40L, 40L));
        model.chat(ChatRequest.of("2"));
        assertThat(quota.usage("t1", "u1")).isEqualTo(new TokenQuota.Usage(30, 40L, 15, 40L,
                Instant.parse("2026-12-10T16:00:00Z")));
        assertThat(quota.usage("t2", null)).isEqualTo(new TokenQuota.Usage(0, 100L, 0, 50L,
                Instant.parse("2026-12-10T16:00:00Z")));
    }

    @Test
    void failingLimitsShouldNotBlockCalls() {
        RequestContext.setTenantId("t1");
        QuotaChatModel model = new QuotaChatModel(new StubChatModel("m").thenReply("a"), new TokenQuota(store,
                tenant -> {
                    throw new IllegalStateException("database down");
                }, "chaos:ai:quota:", clock, SHANGHAI));
        assertThatCode(() -> model.chat(ChatRequest.of("1"))).doesNotThrowAnyException();
    }

    @Test
    void callsWithoutContextShouldNotBeLimited() {
        StubChatModel stub = new StubChatModel("m").thenReply("a").thenReply("b");
        QuotaChatModel model = new QuotaChatModel(stub, quota(1L, 1L));

        model.chat(ChatRequest.of("1"));
        assertThatCode(() -> model.chat(ChatRequest.of("2"))).doesNotThrowAnyException();
    }

    @Test
    void streamUsageShouldBeRecordedWithContextCapturedAtCallTime() {
        RequestContext.setTenantId("t1");
        StubChatModel stub = new StubChatModel("m").thenReply("abc");
        QuotaChatModel model = new QuotaChatModel(stub, quota(100L, null));

        ChatStreamHandle handle = model.stream(ChatRequest.of("1"), new RecordingListener());
        RequestContext.clear();
        handle.completion().join();

        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).isEqualTo(15);
    }

    @Test
    void storeFailuresShouldNotBlockCalls() {
        RequestContext.setTenantId("t1");
        TokenUsageStore broken = new TokenUsageStore() {
            @Override
            public long get(String key) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public long add(String key, long tokens, Duration ttl) {
                throw new IllegalStateException("redis down");
            }
        };
        StubChatModel stub = new StubChatModel("m").thenReply("a");
        QuotaChatModel model = new QuotaChatModel(stub,
                new TokenQuota(broken, 1L, null, "k:", clock, SHANGHAI));

        assertThat(model.chat(ChatRequest.of("1")).text()).isEqualTo("a");
    }

    @Test
    void inMemoryStoreShouldExpireCounters() {
        store.add("k", 5, Duration.ofMinutes(1));
        assertThat(store.add("k", 5, Duration.ofMinutes(1))).isEqualTo(10);

        clock.set(clock.instant().plus(Duration.ofMinutes(2)));

        assertThat(store.get("k")).isZero();
        assertThat(store.add("k", 1, Duration.ofMinutes(1))).isEqualTo(1);
    }

    @Test
    void limitsMustBePositive() {
        assertThatThrownBy(() -> quota(0L, null)).isInstanceOf(IllegalArgumentException.class);
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> now;

        MutableClock(Instant now) {
            this.now = new AtomicReference<>(now);
        }

        void set(Instant instant) {
            now.set(instant);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            MutableClock parent = this;
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return zone;
                }

                @Override
                public Clock withZone(ZoneId other) {
                    return parent.withZone(other);
                }

                @Override
                public Instant instant() {
                    return parent.instant();
                }
            };
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    @Test
    void cancelledStreamShouldBeRecordedByEstimate() {
        RequestContext.setTenantId("t1");
        QuotaChatModel model = new QuotaChatModel(new StubChatModel("m").thenHang(), quota(100L, null));

        model.stream(ChatRequest.of("你好abcd"), new RecordingListener()).cancel();

        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).isEqualTo(3);
    }

    @Test
    void failedStreamShouldOnlyBeRecordedWhenOutputWasReceived() {
        RequestContext.setTenantId("t1");
        AiException error = new AiException(AiErrorCode.AI_UNAVAILABLE, "p", 0, "down", null);
        StubChatModel stub = new StubChatModel("m").thenFail(error, null).thenFail(error, "部分");
        QuotaChatModel model = new QuotaChatModel(stub, quota(100L, null));

        model.stream(ChatRequest.of("你好"), new RecordingListener());
        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).isZero();

        model.stream(ChatRequest.of("你好"), new RecordingListener());
        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).isEqualTo(4);
    }

    @Test
    void missingUsageShouldBeEstimated() {
        RequestContext.setTenantId("t1");
        ChatResponse silent = new ChatResponse("你好", "", List.of(), FinishReason.STOP, TokenUsage.EMPTY, "m");
        ChatModel model = mock(ChatModel.class);
        when(model.info()).thenReturn(new StubChatModel("m").info());
        when(model.chat(any())).thenReturn(silent);
        when(model.stream(any(), any())).thenReturn(new ChatStreamHandle() {
            @Override
            public void cancel() {
            }

            @Override
            public CompletableFuture<ChatResponse> completion() {
                return CompletableFuture.completedFuture(silent);
            }
        });
        QuotaChatModel quotaModel = new QuotaChatModel(model, quota(100L, null));

        quotaModel.chat(ChatRequest.of("你好abcd"));
        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).as("请求 3，回复 2").isEqualTo(5);
        quotaModel.stream(ChatRequest.of("你好abcd"), new RecordingListener());
        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).isEqualTo(10);
    }

    @Test
    void interruptedCallShouldBeRecordedByEstimate() {
        RequestContext.setTenantId("t1");
        ChatModel model = mock(ChatModel.class);
        when(model.info()).thenReturn(new StubChatModel("m").info());
        when(model.chat(any())).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            throw new AiException(AiErrorCode.AI_UNAVAILABLE, "p", 0, "interrupted", null);
        });
        try {
            assertThatThrownBy(() -> new QuotaChatModel(model, quota(100L, null)).chat(ChatRequest.of("你好abcd")))
                    .isInstanceOf(AiException.class);
        } finally {
            Thread.interrupted();
        }
        assertThat(store.get("chaos:ai:quota:tenant:t1:20261210")).isEqualTo(3);
    }
}
