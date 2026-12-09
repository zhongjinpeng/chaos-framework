package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/**
 * {@link ClientCredentialsTokenProvider} 单元测试。
 */
class ClientCredentialsTokenProviderTest {

    @Test
    void shouldRejectBlankClientCredentials() {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());

        assertThatThrownBy(() -> new ClientCredentialsTokenProvider(
                "https://auth.internal", "", "secret", "read", clients))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClientCredentialsTokenProvider(
                "https://auth.internal", "svc", " ", "read", clients))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldCacheValidTokenAndRefreshAfterInvalidate() {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());
        RestTemplate restTemplate = clients.forTimeouts(2500, 5000);
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();

        server.expect(requestTo("https://auth.internal/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, org.hamcrest.Matchers.startsWith("Basic ")))
                .andRespond(withSuccess("{\"access_token\":\"tok-1\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://auth.internal/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"tok-2\",\"expires_in\":300}", MediaType.APPLICATION_JSON));

        ClientCredentialsTokenProvider provider = new ClientCredentialsTokenProvider(
                "https://auth.internal/", "order-svc", "s3cr3t", "internal.read", clients);

        assertThat(provider.token()).isEqualTo("tok-1");
        assertThat(provider.token()).isEqualTo("tok-1");

        provider.invalidate();
        assertThat(provider.token()).isEqualTo("tok-2");
        server.verify();
    }

    @Test
    void shouldFailWhenTokenResponseInvalid() {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());
        RestTemplate restTemplate = clients.forTimeouts(2500, 5000);
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://auth.internal/oauth2/token"))
                .andRespond(withSuccess("{\"access_token\":\"\",\"expires_in\":0}", MediaType.APPLICATION_JSON));

        ClientCredentialsTokenProvider provider = new ClientCredentialsTokenProvider(
                "https://auth.internal", "order-svc", "s3cr3t", "internal.read", clients);

        assertThatThrownBy(provider::token)
                .isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void shouldFailFastDuringBackoffAfterRefreshFailureAndRecoverAfterwards() {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());
        RestTemplate restTemplate = clients.forTimeouts(2500, 5000);
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://auth.internal/oauth2/token")).andRespond(withServerError());
        server.expect(requestTo("https://auth.internal/oauth2/token")).andRespond(withServerError());
        server.expect(requestTo("https://auth.internal/oauth2/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-ok\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        ClientCredentialsTokenProvider provider = new ClientCredentialsTokenProvider(
                "https://auth.internal", "order-svc", "s3cr3t", "internal.read", clients, clock);
        Duration initial = Duration.ofMillis(ClientCredentialsTokenProvider.INITIAL_BACKOFF_MILLIS);

        assertThatThrownBy(provider::token).isNotInstanceOf(IllegalStateException.class);
        // 退避窗口内快速失败，不再访问授权服务
        assertThatThrownBy(provider::token)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("退避");
        now.set(now.get().plus(initial));
        assertThatThrownBy(provider::token).isNotInstanceOf(IllegalStateException.class);
        // 第二次失败后退避翻倍
        now.set(now.get().plus(initial));
        assertThatThrownBy(provider::token).hasMessageContaining("退避");
        now.set(now.get().plus(initial));
        assertThat(provider.token()).isEqualTo("tok-ok");
        server.verify();
    }

    @Test
    void staleInvalidateMustNotDropFreshlyRefreshedToken() {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());
        MockRestServiceServer server = MockRestServiceServer.bindTo(clients.forTimeouts(2500, 5000)).build();
        server.expect(requestTo("https://auth.internal/oauth2/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-1\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://auth.internal/oauth2/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-2\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
        ClientCredentialsTokenProvider provider = new ClientCredentialsTokenProvider(
                "https://auth.internal", "order-svc", "s3cr3t", "internal.read", clients);

        assertThat(provider.token()).isEqualTo("tok-1");
        // 第一个 401 使 tok-1 失效并刷新为 tok-2；同批其余 401 携带的仍是 tok-1，不得再清掉 tok-2
        provider.invalidate("tok-1");
        assertThat(provider.token()).isEqualTo("tok-2");
        provider.invalidate("tok-1");
        provider.invalidate(null);
        assertThat(provider.token()).isEqualTo("tok-2");
        server.verify();
    }

    @Test
    void waitersShouldFailFastWhenRefreshHoldsLockTooLong() throws Exception {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());
        MockRestServiceServer server = MockRestServiceServer.bindTo(clients.forTimeouts(2500, 5000)).build();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        server.expect(requestTo("https://auth.internal/oauth2/token")).andRespond(request -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return withSuccess("{\"access_token\":\"tok-slow\",\"expires_in\":300}", MediaType.APPLICATION_JSON)
                    .createResponse(request);
        });
        ClientCredentialsTokenProvider provider = new ClientCredentialsTokenProvider(
                "https://auth.internal", "order-svc", "s3cr3t", "internal.read", clients, Clock.systemUTC(), 50L);
        java.util.concurrent.CompletableFuture<String> refreshing =
                java.util.concurrent.CompletableFuture.supplyAsync(provider::token);
        assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(provider::token)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("超时");
        release.countDown();
        assertThat(refreshing.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("tok-slow");
        assertThat(provider.token()).isEqualTo("tok-slow");
        server.verify();
    }
}
