package com.chaos.web.reactive.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.push.InMemoryPushTicketStore;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushTicket;
import com.chaos.core.push.PushTicketStore;
import tools.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * WebFlux SSE 推送组件测试：连接登记、票据兑换、接口与推送服务。
 */
class ReactivePushTest {

    private final LocalPushRelay relay = new LocalPushRelay();

    private final InMemoryPushTicketStore tickets = new InMemoryPushTicketStore();

    @Test
    void shouldDeliverOnlyToMatchingTenantAndUserThenRelease() {
        ReactiveSseConnectionRegistry registry = registry(2, 10, Duration.ofMinutes(1));
        StepVerifier.create(registry.connect("t", "u",
                        Flux.just(new PushMessage("m1", "t", "u", "order", "\"missed\""))))
                .assertNext(event -> assertThat(event.comment()).isEqualTo("connected"))
                .assertNext(event -> assertThat(event.id()).isEqualTo("m1"))
                .then(() -> {
                    relay.publish(new PushMessage("other", "u", "order", "\"x\""));
                    relay.publish(new PushMessage("t", "someone", "order", "\"x\""));
                    relay.publish(new PushMessage("t", "u", "order", "\"mine\""));
                    relay.publish(new PushMessage("t", null, "notice", "\"all\""));
                })
                .assertNext(event -> assertThat(event.data()).isEqualTo("\"mine\""))
                .assertNext(event -> assertThat(event.event()).isEqualTo("notice"))
                .then(() -> assertThat(registry.disconnectTenant("t")).isEqualTo(1))
                .expectComplete().verify(Duration.ofSeconds(5));
        assertThat(registry.connectionCount()).isZero();
        assertThat(registry.disconnectUser("t", "u")).isZero();
    }

    @Test
    void shouldEvictOldestRejectOverLimitAndSendHeartbeat() {
        ReactiveSseConnectionRegistry registry = registry(1, 1, Duration.ofMillis(20));
        StepVerifier.create(registry.connect("t", "u", Flux.empty()))
                .assertNext(event -> assertThat(event.comment()).isEqualTo("connected"))
                .assertNext(event -> assertThat(event.comment()).isEqualTo("heartbeat"))
                .then(() -> {
                    assertThat(registry.isFull()).isTrue();
                    StepVerifier.create(registry.connect("t", "another", Flux.empty()))
                            .expectError(ChaosException.class).verify(Duration.ofSeconds(5));
                    registry.connect("t", "u", Flux.empty()).subscribe();
                })
                .thenConsumeWhile(event -> "heartbeat".equals(event.comment()))
                .expectComplete().verify(Duration.ofSeconds(5));
        assertThat(registry.connectionCount()).isEqualTo(1);
        registry.close();
        assertThat(registry.connectionCount()).isZero();
        assertThat(registry.isFull()).isTrue();
    }

    @Test
    void shouldKeepSlowClientConnectedAndReleaseOnCancel() {
        ReactiveSseConnectionRegistry registry = registry(1, 10, Duration.ofMinutes(1));
        StepVerifier.create(registry.connect("t", "slow", Flux.empty()), 1)
                .expectNextCount(1)
                .then(() -> {
                    for (int i = 0; i < 2_000; i++) {
                        relay.publish(new PushMessage("t", "slow", "e", "1"));
                    }
                })
                .then(() -> assertThat(registry.connectionCount()).isEqualTo(1))
                .thenCancel().verify(Duration.ofSeconds(5));
        assertThat(registry.connectionCount()).isZero();
    }

    @Test
    void shouldExchangeTicketOnceAndReplayMissedMessages() {
        WebTestClient client = client(tickets, registry(5, 10, Duration.ofMinutes(1)), null);
        String ticket = tickets.issue("t", "u", Duration.ofMinutes(1)).ticket();
        Flux<ServerSentEvent> events = client.get().uri("/api/push/connect?ticket=" + ticket)
                .accept(MediaType.TEXT_EVENT_STREAM).header("Last-Event-ID", "e1").exchange()
                .expectStatus().isOk().returnResult(ServerSentEvent.class).getResponseBody();
        StepVerifier.create(events).expectNextCount(1)
                .assertNext(event -> assertThat(event.id()).isEqualTo("after-e1"))
                .thenCancel().verify(Duration.ofSeconds(5));

        connect(client, "?ticket=" + ticket).expectStatus().isUnauthorized();
        connect(client, "").expectStatus().isUnauthorized();
        client.post().uri("/api/push/tickets").exchange().expectStatus().is5xxServerError();
    }

    @Test
    void shouldReturn503WhenTicketStoreFailsAnd429WhenFull() {
        PushTicketStore broken = new PushTicketStore() {
            @Override
            public PushTicket issue(String tenantId, String userId, Duration ttl) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public Optional<PushTicket> consume(String ticket) {
                throw new IllegalStateException("redis down");
            }
        };
        connect(client(broken, registry(1, 1, Duration.ofMinutes(1)), null), "?ticket=x")
                .expectStatus().isEqualTo(503);

        ReactiveSseConnectionRegistry full = registry(1, 1, Duration.ofMinutes(1));
        full.connect("t", "first", Flux.empty()).subscribe();
        WebTestClient client = client(tickets, full, "u2");
        connect(client, "").expectStatus().isEqualTo(429);
        client.post().uri("/api/push/tickets").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.ticket").isNotEmpty();
    }

    /**
     * 补发回调同步抛出异常时请求失败，且不能占用连接槽位（与 Servlet 栈修复的泄漏场景对应）。
     */
    @Test
    void shouldNotLeakSlotWhenReplayHandlerThrows() {
        ReactiveSseConnectionRegistry registry = registry(1, 1, Duration.ofMinutes(1));
        WebFilter identity = (exchange, chain) -> chain.filter(exchange)
                .contextWrite(context -> context.put(RequestContextSnapshot.class, snapshot("u")));
        WebTestClient client = WebTestClient.bindToController(new ReactivePushController(registry, tickets,
                        Duration.ofSeconds(30), (tenantId, user, lastEventId) -> {
                            throw new IllegalStateException("replay store down");
                        }))
                .webFilter(identity)
                .build();

        client.get().uri("/api/push/connect").accept(MediaType.TEXT_EVENT_STREAM).header("Last-Event-ID", "e1")
                .exchange().expectStatus().is5xxServerError();
        assertThat(registry.connectionCount()).isZero();
        assertThat(registry.isFull()).isFalse();
    }

    @Test
    void shouldPublishWithCurrentTenantAndRejectInvalidInput() {
        List<PushMessage> published = new ArrayList<>();
        relay.subscribe(published::add);
        ReactivePushService push = new ReactivePushService(relay, new ObjectMapper());
        push.pushToUser("u", "order", Map.of("id", 1)).then(push.pushToTenant("notice", "hi"))
                .contextWrite(context -> context.put(RequestContextSnapshot.class, snapshot("u"))).block();
        assertThat(published).extracting(PushMessage::tenantId).containsExactly("t", "t");
        assertThat(published).extracting(PushMessage::data).containsExactly("{\"id\":1}", "\"hi\"");

        StepVerifier.create(push.pushToUser(null, "t", " ", "order", 1)).verifyError(IllegalArgumentException.class);
        StepVerifier.create(push.pushToTenant(null, "t", "order", new UnserializablePayload())).verifyError(IllegalArgumentException.class);
    }

    private ReactiveSseConnectionRegistry registry(int perUser, int total, Duration heartbeat) {
        return new ReactiveSseConnectionRegistry(relay, Duration.ofMinutes(1), heartbeat, perUser, total);
    }

    private static WebTestClient client(PushTicketStore store, ReactiveSseConnectionRegistry registry, String userId) {
        WebFilter identity = (exchange, chain) -> userId == null
                ? chain.filter(exchange)
                : chain.filter(exchange)
                        .contextWrite(context -> context.put(RequestContextSnapshot.class, snapshot(userId)));
        return WebTestClient.bindToController(new ReactivePushController(registry, store, Duration.ofSeconds(30),
                        (tenantId, user, lastEventId) ->
                                Flux.just(new PushMessage("after-" + lastEventId, tenantId, user, "order", "1"))))
                .webFilter(identity, new ReactivePushTicketWebFilter(store))
                .build();
    }

    private static WebTestClient.ResponseSpec connect(WebTestClient client, String query) {
        return client.get().uri("/api/push/connect" + query).accept(MediaType.TEXT_EVENT_STREAM).exchange();
    }

    private static RequestContextSnapshot snapshot(String userId) {
        return new RequestContextSnapshot("trace", "span", "t", userId, "app");
    }

    /**
     * Jackson 3 默认允许序列化无属性对象（{@code FAIL_ON_EMPTY_BEANS=false}），用 getter 抛异常的对象模拟无法序列化的载荷。
     */
    static final class UnserializablePayload {

        public String getValue() {
            throw new IllegalStateException("not serializable");
        }
    }
}
