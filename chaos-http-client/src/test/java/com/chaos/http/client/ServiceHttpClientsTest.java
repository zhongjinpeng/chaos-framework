package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

/**
 * {@link ServiceHttpClients} 单元测试。
 */
class ServiceHttpClientsTest {

    @Test
    void shouldRejectNonPositiveTimeoutsAndCacheByTimeoutPair() {
        ServiceHttpClients clients = new ServiceHttpClients(RestClient.builder());

        assertThatThrownBy(() -> clients.forTimeouts(0, 1000)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> clients.forTimeouts(1000, 0)).isInstanceOf(IllegalArgumentException.class);

        RestClient first = clients.forTimeouts(500, 1500);
        RestClient second = clients.forTimeouts(500, 1500);
        RestClient different = clients.forTimeouts(500, 2000);

        assertThat(first).isSameAs(second);
        assertThat(first).isNotSameAs(different);
        clients.close();
    }

    @Test
    void shouldNotModifyCallerBuilder() {
        RestClient.Builder builder = RestClient.builder();
        ServiceHttpClients clients = new ServiceHttpClients(builder);
        clients.forTimeouts(1000, 1000);

        List<ClientHttpRequestInterceptor> interceptors = new ArrayList<>();
        builder.requestInterceptors(interceptors::addAll);
        assertThat(interceptors).isEmpty();
        clients.close();
    }

    @Test
    void shouldDisableAutomaticRedirects() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            byte[] body = "redirected".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        ServiceHttpClients clients = new ServiceHttpClients(RestClient.builder());
        try {
            ResponseEntity<String> response = clients.forTimeouts(1000, 1000).get()
                    .uri("http://127.0.0.1:" + server.getAddress().getPort() + "/redirect")
                    .retrieve()
                    .toEntity(String.class);
            assertThat(response.getStatusCode().value()).isEqualTo(302);
        } finally {
            clients.close();
            server.stop(0);
        }
    }

    @Test
    void shouldKeepEvictedClientsUsableAndCloseThemOnlyOnShutdown() {
        ServiceHttpClients clients = new ServiceHttpClients(RestClient.builder());

        RestClient first = clients.forTimeouts(100, 100);
        java.net.http.HttpClient firstHttpClient = clients.jdkHttpClient(100, 100);
        assertThat(firstHttpClient.isTerminated()).isFalse();

        // 填满 MAX_CLIENTS（32）后触发第 33 个组合：旧组合移出缓存，但调用方仍持有，不得被关闭
        for (int i = 2; i <= ServiceHttpClients.MAX_CLIENTS + 1; i++) {
            clients.forTimeouts(100 + i, 100 + i);
        }
        assertThat(firstHttpClient.isTerminated()).isFalse();
        assertThat(clients.forTimeouts(100, 100)).isNotSameAs(first);

        // 当前活跃客户端在 close() 后同样终止底层 HttpClient
        clients.forTimeouts(500, 500);
        java.net.http.HttpClient latestHttpClient = clients.jdkHttpClient(500, 500);
        assertThat(latestHttpClient.isTerminated()).isFalse();

        clients.close();
        assertThat(latestHttpClient.isTerminated()).isTrue();
        assertThat(firstHttpClient.isTerminated()).isTrue();
    }

    @Test
    void shouldBoundErrorBodyRead() throws IOException {
        byte[] huge = new byte[BoundedErrorResponses.MAX_ERROR_BODY_BYTES * 4];
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fail", exchange -> {
            exchange.sendResponseHeaders(502, huge.length);
            exchange.getResponseBody().write(huge);
            exchange.close();
        });
        server.start();
        ServiceHttpClients clients = new ServiceHttpClients(RestClient.builder());
        try {
            RestClient client = clients.forTimeouts(1000, 1000);
            assertThatThrownBy(() -> client.get()
                    .uri("http://127.0.0.1:" + server.getAddress().getPort() + "/fail")
                    .retrieve()
                    .toBodilessEntity())
                    .isInstanceOfSatisfying(HttpServerErrorException.class,
                            ex -> assertThat(ex.getResponseBodyAsByteArray())
                                    .hasSize(BoundedErrorResponses.MAX_ERROR_BODY_BYTES));
        } finally {
            clients.close();
            server.stop(0);
        }
    }
}
