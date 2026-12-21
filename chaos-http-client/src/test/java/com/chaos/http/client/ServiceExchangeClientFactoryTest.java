package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link ServiceExchangeClientFactory} 单元测试。
 */
class ServiceExchangeClientFactoryTest {

    private HttpServer server;

    private String baseUrl;

    private ServiceHttpClients httpClients;

    private final AtomicReference<String> seenCaller = new AtomicReference<>();

    private final AtomicReference<String> seenTenant = new AtomicReference<>();

    private final AtomicReference<String> seenOperator = new AtomicReference<>();

    private final AtomicReference<String> seenIdempotencyKey = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        httpClients = new ServiceHttpClients(RestClient.builder());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/demo/submit", exchange -> {
            seenCaller.set(exchange.getRequestHeaders().getFirst("X-Demo-Caller"));
            seenTenant.set(exchange.getRequestHeaders().getFirst("X-Demo-Tenant"));
            seenOperator.set(exchange.getRequestHeaders().getFirst("X-Demo-Operator"));
            seenIdempotencyKey.set(exchange.getRequestHeaders().getFirst(ChaosHeaders.IDEMPOTENCY_KEY));
            byte[] bytes = "{\"code\":\"0\",\"message\":\"OK\",\"data\":{\"value\":\"done\"}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/internal/demo/large", exchange -> {
            byte[] bytes = ("{\"code\":\"0\",\"message\":\"OK\",\"data\":{\"value\":\""
                    + "x".repeat(256) + "\"}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        RequestContext.clear();
        if (httpClients != null) {
            httpClients.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void shouldInjectDelegatedHeadersIdempotencyKeyAndEnforceResponseBound() {
        ServiceClientProperties properties = new ServiceClientProperties();
        properties.setBaseUrl(baseUrl);
        properties.setCaller("lims");
        properties.setMaxResponseBytes(128);

        RequestContext.setTenantId("tenant-a");

        ServiceExchangeClientFactory factory = ServiceExchangeClientFactory.builder(httpClients, new ObjectMapper())
                .properties(properties)
                .expectedPathPrefix("/internal/demo")
                .expectedCaller("lims")
                .callerHeader("X-Demo-Caller")
                .tokenProvider(staticToken("svc-token"))
                .delegatedHeaders("X-Demo-Tenant", "X-Demo-Operator")
                .operatorFallbackToCaller(true)
                .autoIdempotencyKey(true)
                .build();

        DemoHttpApi proxy = factory.createProxy(DemoHttpApi.class);
        DemoPayload result = proxy.submit();

        assertThat(result.value()).isEqualTo("done");
        assertThat(seenCaller.get()).isEqualTo("lims");
        assertThat(seenTenant.get()).isEqualTo("tenant-a");
        assertThat(seenOperator.get()).isEqualTo("lims");
        assertThat(seenIdempotencyKey.get()).isNotBlank();

        assertThatThrownBy(proxy::large)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("超过上限");
    }

    @Test
    void shouldRejectInvalidCallerAndSelectTokenProviderBySecret() {
        ServiceClientProperties properties = new ServiceClientProperties();
        properties.setBaseUrl(baseUrl);
        properties.setCaller("wrong");

        assertThatThrownBy(() -> ServiceExchangeClientFactory.builder(httpClients, new ObjectMapper())
                .properties(properties)
                .expectedCaller("lims")
                .build())
                .isInstanceOf(IllegalArgumentException.class);

        ServiceClientProperties noSecret = new ServiceClientProperties();
        noSecret.setAuthBase(baseUrl);
        noSecret.setClientId("lims");
        assertThat(ServiceExchangeClientFactory.tokenProvider(noSecret, "demo:call", httpClients, true))
                .isInstanceOf(RequestBearerTokenProvider.class);
        assertThatThrownBy(() -> ServiceExchangeClientFactory.tokenProvider(noSecret, "demo:call", httpClients, false))
                .isInstanceOf(IllegalArgumentException.class);

        ServiceClientProperties withSecret = new ServiceClientProperties();
        withSecret.setAuthBase(baseUrl);
        withSecret.setClientId("lims");
        withSecret.setClientSecret("secret-value");
        assertThat(ServiceExchangeClientFactory.tokenProvider(withSecret, "demo:call", httpClients, true))
                .isInstanceOf(ClientCredentialsTokenProvider.class);
    }

    private static ServiceTokenProvider staticToken(String token) {
        return new ServiceTokenProvider() {
            @Override
            public String token() {
                return token;
            }

            @Override
            public void invalidate() {
            }
        };
    }

    @HttpExchange("/internal/demo")
    interface DemoHttpApi {

        @PostExchange("/submit")
        DemoPayload submit();

        @GetExchange("/large")
        DemoPayload large();
    }

    record DemoPayload(String value) {
    }
}
