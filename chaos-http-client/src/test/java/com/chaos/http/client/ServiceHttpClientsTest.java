package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

/**
 * {@link ServiceHttpClients} 单元测试。
 */
class ServiceHttpClientsTest {

    @Test
    void shouldRejectNonPositiveTimeoutsAndCacheByTimeoutPair() {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());

        assertThatThrownBy(() -> clients.forTimeouts(0, 1000)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> clients.forTimeouts(1000, 0)).isInstanceOf(IllegalArgumentException.class);

        RestTemplate first = clients.forTimeouts(500, 1500);
        RestTemplate second = clients.forTimeouts(500, 1500);
        RestTemplate different = clients.forTimeouts(500, 2000);

        assertThat(first).isSameAs(second);
        assertThat(first).isNotSameAs(different);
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
        try {
            ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());
            RestTemplate restTemplate = clients.forTimeouts(1000, 1000);
            ResponseEntity<String> response = restTemplate.getForEntity(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/redirect",
                    String.class);
            assertThat(response.getStatusCode().value()).isEqualTo(302);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldKeepEvictedClientsUsableAndCloseThemOnlyOnShutdown() throws Exception {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());

        RestTemplate first = clients.forTimeouts(100, 100);
        java.net.http.HttpClient firstHttpClient = extractJdkHttpClient(first);
        assertThat(firstHttpClient.isTerminated()).isFalse();

        // 填满 MAX_CLIENTS（32）后触发第 33 个组合：旧组合移出缓存，但调用方仍持有，不得被关闭
        for (int i = 2; i <= ServiceHttpClients.MAX_CLIENTS + 1; i++) {
            clients.forTimeouts(100 + i, 100 + i);
        }
        assertThat(firstHttpClient.isTerminated()).isFalse();
        assertThat(clients.forTimeouts(100, 100)).isNotSameAs(first);

        // 当前活跃客户端在 close() 后同样终止底层 HttpClient
        RestTemplate latest = clients.forTimeouts(500, 500);
        java.net.http.HttpClient latestHttpClient = extractJdkHttpClient(latest);
        assertThat(latestHttpClient.isTerminated()).isFalse();

        clients.close();
        assertThat(latestHttpClient.isTerminated()).isTrue();
        assertThat(firstHttpClient.isTerminated()).isTrue();
    }

    private static java.net.http.HttpClient extractJdkHttpClient(RestTemplate restTemplate) throws Exception {
        Object factory = restTemplate.getRequestFactory();
        while (factory instanceof org.springframework.http.client.AbstractClientHttpRequestFactoryWrapper wrapper) {
            java.lang.reflect.Field delegateField =
                    org.springframework.http.client.AbstractClientHttpRequestFactoryWrapper.class
                            .getDeclaredField("requestFactory");
            delegateField.setAccessible(true);
            factory = delegateField.get(wrapper);
        }
        java.lang.reflect.Field httpClientField =
                org.springframework.http.client.JdkClientHttpRequestFactory.class.getDeclaredField("httpClient");
        httpClientField.setAccessible(true);
        return (java.net.http.HttpClient) httpClientField.get(factory);
    }

    @Test
    void shouldBoundErrorBodyReadByDefaultErrorHandler() throws IOException {
        ServiceHttpClients clients = new ServiceHttpClients(new RestTemplateBuilder());
        RestTemplate template = clients.forTimeouts(1000, 1000);

        assertThat(template.getErrorHandler()).isInstanceOf(ServiceHttpClients.BoundedResponseErrorHandler.class);
        byte[] huge = new byte[ServiceHttpClients.MAX_ERROR_BODY_BYTES * 4];
        var response = new org.springframework.mock.http.client.MockClientHttpResponse(
                huge, org.springframework.http.HttpStatus.BAD_GATEWAY);
        assertThatThrownBy(() -> template.getErrorHandler().handleError(
                java.net.URI.create("http://svc/x"), org.springframework.http.HttpMethod.GET, response))
                .isInstanceOfSatisfying(org.springframework.web.client.HttpServerErrorException.class,
                        ex -> assertThat(ex.getResponseBodyAsByteArray())
                                .hasSize(ServiceHttpClients.MAX_ERROR_BODY_BYTES));
        clients.close();
    }
}
