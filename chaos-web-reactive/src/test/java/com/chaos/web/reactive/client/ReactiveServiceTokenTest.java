package com.chaos.web.reactive.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 响应式服务令牌透传与申请测试。
 */
class ReactiveServiceTokenTest {

    private final AtomicReference<String> sentAuthorization = new AtomicReference<>();

    private HttpStatus downstreamStatus = HttpStatus.OK;

    private Instant now = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void shouldRelayAuthenticatedTokenAndStayAnonymousWithoutOne() {
        WebClient client = client(RelayedBearerToken.provider());

        call(client).contextWrite(ctx -> ctx.put(RelayedBearerToken.class, new RelayedBearerToken("user-jwt"))).block();
        assertThat(sentAuthorization).hasValue("Bearer user-jwt");

        call(client).block();
        assertThat(sentAuthorization).hasValue(null);
        assertThat(new RelayedBearerToken("user-jwt").toString()).doesNotContain("user-jwt");
    }

    @Test
    void shouldNotOverrideExplicitAuthorization() {
        client(() -> Mono.just("service-token")).get().uri("http://inventory/x")
                .header(HttpHeaders.AUTHORIZATION, "Basic abc").retrieve().toBodilessEntity().block();
        assertThat(sentAuthorization).hasValue("Basic abc");
    }

    @Test
    void shouldFailInsteadOfSendingAnonymouslyWhenTokenUnavailable() {
        sentAuthorization.set("untouched");
        WebClient client = client(() -> Mono.error(new IllegalStateException("auth server down")));
        assertThatThrownBy(() -> call(client).block()).hasMessageContaining("auth server down");
        assertThat(sentAuthorization).hasValue("untouched");
    }

    @Test
    void shouldCacheClientCredentialsTokenUntilExpiryOrRejection() {
        AtomicInteger issued = new AtomicInteger();
        ReactiveClientCredentialsTokenProvider provider = provider(request -> Mono.fromSupplier(() -> {
            // 密钥含 + 与 %，必须先编码，授权服务器才能还原
            assertThat(request.headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo(
                    "Basic " + HttpHeaders.encodeBasicAuth("svc", "a%2Bb%25c%2Fd%3D", null));
            return json("{\"access_token\":\"t" + issued.incrementAndGet() + "\",\"expires_in\":300}");
        }));

        assertThat(Flux.range(0, 10).flatMap(i -> provider.token()).distinct().collectList().block())
                .containsExactly("t1");
        now = now.plusSeconds(271);
        assertThat(provider.token().block()).isEqualTo("t2");

        downstreamStatus = HttpStatus.UNAUTHORIZED;
        client(provider).get().uri("http://inventory/x").exchangeToMono(ClientResponse::releaseBody).block();
        assertThat(sentAuthorization).hasValue("Bearer t2");
        // 刚签发的令牌被某个下游以 401 拒绝时不立即重申：否则一个配置错误的下游就能把每次调用都放大成一次令牌申请。
        assertThat(provider.token().block()).isEqualTo("t2");
        assertThat(issued).hasValue(2);
        now = now.plus(ReactiveClientCredentialsTokenProvider.MIN_REJECTED_TOKEN_AGE);
        assertThat(provider.token().block()).isEqualTo("t3");
        assertThat(provider.token().block()).isEqualTo("t3");
    }

    @Test
    void shouldNotCacheFailedTokenRequest() {
        AtomicInteger calls = new AtomicInteger();
        ReactiveClientCredentialsTokenProvider provider = provider(request -> Mono.fromSupplier(() ->
                calls.incrementAndGet() == 1 ? json("{}") : json("{\"access_token\":\"ok\",\"expires_in\":300}")));
        assertThatThrownBy(() -> provider.token().block()).isInstanceOf(IllegalStateException.class);
        // 退避期内直接失败，不访问授权服务
        assertThatThrownBy(() -> provider.token().block()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("退避");
        assertThat(calls).hasValue(1);
        now = now.plusSeconds(2);
        assertThat(provider.token().block()).isEqualTo("ok");
    }

    private ReactiveClientCredentialsTokenProvider provider(ExchangeFunction authServer) {
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        };
        return new ReactiveClientCredentialsTokenProvider(WebClient.builder().exchangeFunction(authServer).build(),
                "http://auth/oauth2/token", "svc", "a+b%c/d=", "", clock);
    }

    private WebClient client(ReactiveServiceTokenProvider provider) {
        return WebClient.builder().exchangeFunction(request -> {
            sentAuthorization.set(request.headers().getFirst(HttpHeaders.AUTHORIZATION));
            return Mono.just(ClientResponse.create(downstreamStatus).build());
        }).filter(new ReactiveServiceTokenExchangeFilterFunction(provider)).build();
    }

    private static Mono<?> call(WebClient client) {
        return client.get().uri("http://inventory/x").retrieve().toBodilessEntity();
    }

    private static ClientResponse json(String body) {
        return ClientResponse.create(HttpStatus.OK)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE).body(body).build();
    }
}
