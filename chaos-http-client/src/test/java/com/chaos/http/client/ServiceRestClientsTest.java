package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.exception.BizException;
import com.chaos.core.result.ApiResult;
import com.chaos.core.result.DefaultApiResult;
import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.RestClient;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * {@link ServiceRestClients} 统一 {@link ApiResult} 拆包与错误码翻译单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ServiceRestClientsTest {

    private HttpServer server;

    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/items/ok", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String body = "{\"code\":\"0\",\"message\":\"OK\",\"data\":{\"id\":\"item-1\",\"auth\":\""
                    + (auth == null ? "" : auth) + "\"}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/api/items/biz-fail", exchange -> {
            byte[] bytes = "{\"code\":\"ITEM_LOCKED\",\"message\":\"库存已锁定\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/api/items/http-fail", exchange -> {
            byte[] bytes = "{\"code\":\"ITEM_NOT_FOUND\",\"message\":\"商品不存在\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(404, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/api/items/unauthorized", exchange -> {
            byte[] bytes = "{\"code\":\"COMMON_UNAUTHORIZED\",\"message\":\"token expired\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(401, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        com.chaos.core.context.RequestContext.clear();
    }

    /**
     * 内网目标（这里是回环地址）收到从请求上下文透传的身份请求头。
     */
    @Test
    void shouldPropagateIdentityHeadersToInternalTarget() {
        java.util.concurrent.atomic.AtomicReference<String> tenant = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> user = new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext("/api/identity", exchange -> {
            tenant.set(exchange.getRequestHeaders().getFirst("X-Tenant-Id"));
            user.set(exchange.getRequestHeaders().getFirst("X-User-Id"));
            byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        com.chaos.core.context.RequestContext.setTenantId("tenant-1");
        com.chaos.core.context.RequestContext.setUserId("1001");
        ServiceRestClients clients = new ServiceRestClients(new ServiceHttpClients(RestClient.builder()));

        clients.createRestClient(baseUrl, 1000, 2000).get().uri("/api/identity").retrieve().toBodilessEntity();

        assertThat(tenant.get()).isEqualTo("tenant-1");
        assertThat(user.get()).isEqualTo("1001");
    }

    @Test
    void shouldAutoUnwrapApiResultEnvelopeAndTranslateErrorsViaHttpExchangeProxy() {
        ServiceHttpClients httpClients = new ServiceHttpClients(RestClient.builder());
        ServiceTokenProvider tokenProvider = new ServiceTokenProvider() {
            @Override
            public String token() {
                return "svc-jwt";
            }

            @Override
            public void invalidate() {
            }
        };
        ServiceRestClients restClients = new ServiceRestClients(
                httpClients,
                tokenProvider,
                new ObjectMapper(),
                null);

        ItemExchange proxy = restClients.createProxy(ItemExchange.class, baseUrl, 2000, 2000);

        // 1) 直接返回 DTO 时自动拆包 data 并注入 Bearer 令牌
        ItemDto direct = proxy.getDirect("1");
        assertThat(direct.id()).isEqualTo("item-1");
        assertThat(direct.auth()).isEqualTo("Bearer svc-jwt");

        // 2) 声明返回接口 ApiResult<ItemDto> 时反序列化为 DefaultApiResult 并支持 unwrap(...)
        ApiResult<ItemDto> interfaceResult = proxy.getInterfaceEnvelope();
        assertThat(restClients.unwrap(interfaceResult).id()).isEqualTo("item-1");

        // 3) 声明返回 DefaultApiResult<ItemDto> 且业务码非成功时保留原信封，交由 unwrap(...) 统一翻译为 BizException
        DefaultApiResult<ItemDto> failedEnvelope = proxy.getExplicitFailedEnvelope();
        assertThat(failedEnvelope.isSuccess()).isFalse();
        assertThatThrownBy(() -> restClients.unwrap(failedEnvelope))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("库存已锁定");

        // 4) 直接返回 DTO 但响应为业务失败信封或 HTTP 404 错误信封时自动翻译为 BizException
        assertThatThrownBy(proxy::getDirectBizFail)
                .isInstanceOf(BizException.class)
                .hasMessageContaining("库存已锁定");
        assertThatThrownBy(proxy::getHttpFail)
                .isInstanceOf(BizException.class)
                .hasMessageContaining("商品不存在");
    }

    @Test
    void shouldInvalidateSentTokenAndSurfaceBadGatewayWhenDownstreamReturns401() {
        java.util.List<String> invalidated = new java.util.ArrayList<>();
        ServiceTokenProvider tokenProvider = new ServiceTokenProvider() {
            @Override
            public String token() {
                return "svc-jwt";
            }

            @Override
            public void invalidate() {
                invalidated.add("*");
            }

            @Override
            public void invalidate(String staleToken) {
                invalidated.add(staleToken);
            }
        };
        ServiceRestClients restClients = new ServiceRestClients(
                new ServiceHttpClients(RestClient.builder()), tokenProvider, new ObjectMapper(), null);
        ItemExchange proxy = restClients.createProxy(ItemExchange.class, baseUrl, 2000, 2000);

        assertThatThrownBy(proxy::getUnauthorized)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).errorCode().code()).isEqualTo("COMMON_BAD_GATEWAY"));
        assertThat(invalidated).containsExactly("svc-jwt");
    }

    record ItemDto(String id, String auth) {
    }

    @HttpExchange("/api/items")
    interface ItemExchange {

        @GetExchange("/ok")
        ItemDto getDirect(@RequestParam("id") String id);

        @GetExchange("/ok")
        ApiResult<ItemDto> getInterfaceEnvelope();

        @GetExchange("/biz-fail")
        DefaultApiResult<ItemDto> getExplicitFailedEnvelope();

        @GetExchange("/biz-fail")
        ItemDto getDirectBizFail();

        @GetExchange("/http-fail")
        ItemDto getHttpFail();

        @GetExchange("/unauthorized")
        ItemDto getUnauthorized();
    }
}
