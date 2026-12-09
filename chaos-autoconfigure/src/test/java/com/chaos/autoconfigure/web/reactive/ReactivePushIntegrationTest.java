package com.chaos.autoconfigure.web.reactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import com.chaos.core.push.PushTicketStore;
import com.chaos.web.reactive.push.ReactivePushReplayHandler;
import com.chaos.web.reactive.push.ReactivePushService;
import com.chaos.web.reactive.push.ReactiveSseConnectionRegistry;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.codec.CodecsAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.reactive.WebFluxAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * WebFlux SSE 推送端到端测试，启用 Bearer 认证以覆盖票据建连。
 */
class ReactivePushIntegrationTest {

    private static final ParameterizedTypeReference<ServerSentEvent<String>> EVENT = new ParameterizedTypeReference<>() {
    };

    private final ReactiveWebApplicationContextRunner runner = new ReactiveWebApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("org.springframework.cloud.gateway"))
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, CodecsAutoConfiguration.class,
                    WebFluxAutoConfiguration.class, ChaosWebReactiveAutoConfiguration.class))
            .withBean(ReactiveJwtDecoder.class, () -> token -> Mono.error(new JwtException("invalid")))
            .withBean(ReactivePushReplayHandler.class, () -> (tenantId, userId, lastEventId) ->
                    Flux.just(new PushMessage("e2", tenantId, userId, "order", "\"missed-after-" + lastEventId + "\"")))
            .withPropertyValues("chaos.web.reactive.push.enabled=true", "chaos.web.reactive.security.enabled=true",
                    "chaos.web.reactive.push.max-total-connections=1");

    @Test
    void shouldConnectWithSingleUseTicketReplayThenDeliverLiveMessages() {
        runner.run(context -> {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            PushTicketStore tickets = context.getBean(PushTicketStore.class);
            ReactiveSseConnectionRegistry registry = context.getBean(ReactiveSseConnectionRegistry.class);
            ReactivePushService push = context.getBean(ReactivePushService.class);
            String ticket = tickets.issue("tenant-a", "u1", Duration.ofMinutes(1)).ticket();

            Flux<ServerSentEvent<String>> events = client.get().uri("/api/push/connect?ticket=" + ticket)
                    .accept(MediaType.TEXT_EVENT_STREAM).header("Last-Event-ID", "e1").exchange()
                    .expectStatus().isOk().returnResult(EVENT).getResponseBody();
            StepVerifier.create(events)
                    .assertNext(event -> assertThat(event.comment()).isEqualTo("connected"))
                    .assertNext(event -> {
                        assertThat(event.id()).isEqualTo("e2");
                        assertThat(event.data()).contains("missed-after-e1");
                    })
                    .then(() -> {
                        push.pushToUser(null, "tenant-b", "u1", "order", "other-tenant").block();
                        push.pushToUser("e3", "tenant-a", "u1", "order", Map.of("id", 1)).block();
                        push.pushToTenant(null, "tenant-a", "notice", "all").block();
                    })
                    .assertNext(event -> {
                        assertThat(event.id()).isEqualTo("e3");
                        assertThat(event.data()).isEqualTo("{\"id\":1}");
                    })
                    .assertNext(event -> assertThat(event.event()).isEqualTo("notice"))
                    .then(() -> {
                        assertThat(registry.connectionCount()).isEqualTo(1);
                        String another = tickets.issue("tenant-a", "u2", Duration.ofMinutes(1)).ticket();
                        status(client, "/api/push/connect?ticket=" + another, 429);
                        assertThat(registry.disconnectUser("tenant-a", "u1")).isEqualTo(1);
                    })
                    .expectComplete()
                    .verify(Duration.ofSeconds(10));
            assertThat(registry.connectionCount()).isZero();

            status(client, "/api/push/connect?ticket=" + ticket, 401);
            status(client, "/api/push/connect", 401);
            client.post().uri("/api/push/tickets").exchange().expectStatus().isUnauthorized();
        });
    }

    @Test
    void shouldIssueTicketForAuthenticatedUser() {
        runner.withPropertyValues("chaos.web.reactive.security.enabled=false")
                .withBean("identity", org.springframework.web.server.WebFilter.class, () -> (exchange, chain) ->
                        chain.filter(exchange).contextWrite(context -> context.put(RequestContextSnapshot.class,
                                new RequestContextSnapshot("t", "s", "tenant-a", "u9", "app"))))
                .run(context -> WebTestClient.bindToApplicationContext(context).build()
                        .post().uri("/api/push/tickets").exchange().expectStatus().isOk()
                        .expectBody().jsonPath("$.data.ticket").isNotEmpty());
    }

    @Test
    void shouldEvictOldestConnectionAndKeepSlowClientConnected() {
        com.chaos.core.push.LocalPushRelay relay = new com.chaos.core.push.LocalPushRelay();
        ReactiveSseConnectionRegistry registry = new ReactiveSseConnectionRegistry(
                relay, Duration.ofMinutes(1), Duration.ofMinutes(1), 1, 10);
        StepVerifier.create(registry.connect("t", "u", Flux.empty()))
                .expectNextCount(1)
                .then(() -> registry.connect("t", "u", Flux.empty()).subscribe())
                .expectComplete().verify(Duration.ofSeconds(5));
        assertThat(registry.connectionCount()).isEqualTo(1);

        StepVerifier.create(registry.connect("t", "slow", Flux.empty()), 1)
                .expectNextCount(1)
                .then(() -> {
                    for (int i = 0; i < 2_000; i++) {
                        relay.publish(new PushMessage("t", "slow", "e", "1"));
                    }
                })
                // 慢客户端缓冲写满后丢弃新消息并计数，连接保持（与 Servlet 栈一致），取消后释放槽位
                .then(() -> assertThat(registry.connectionCount()).isEqualTo(2))
                .thenCancel().verify(Duration.ofSeconds(5));
        assertThat(registry.connectionCount()).isEqualTo(1);
        registry.close();
        assertThat(registry.connectionCount()).isZero();
    }

    @Test
    void shouldUseRedisRelayWhenReactivePushEnabled() {
        runner.withConfiguration(AutoConfigurations.of(ChaosRedisAutoConfiguration.class))
                .withBean(RedisConnectionFactory.class, () -> Mockito.mock(RedisConnectionFactory.class,
                        Mockito.RETURNS_DEEP_STUBS))
                .withBean("noRedisSubscription", BeanPostProcessor.class, () -> new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) {
                        // 没有真实 Redis，替换监听容器以免启动时订阅
                        return bean instanceof RedisMessageListenerContainer
                                ? Mockito.mock(RedisMessageListenerContainer.class)
                                : bean;
                    }
                })
                .run(context -> assertThat(context.getBeanFactory().getBeanNamesForType(PushRelay.class, true, false))
                        .containsExactly("redisPushRelay"));
    }

    private static void status(WebTestClient client, String uri, int expected) {
        client.get().uri(uri).accept(MediaType.TEXT_EVENT_STREAM).exchange().expectStatus().isEqualTo(expected);
    }
}
