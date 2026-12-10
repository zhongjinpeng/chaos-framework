package com.chaos.http.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.trace.TraceContext;
import tools.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 服务间 HTTP 客户端测试。
 */
class ServiceHttpClientTest {

    /**
     * 成功响应应解包 data，并携带幂等键。
     */
    @Test
    void shouldUnwrapDataAndSendIdempotencyKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient rest = builder.build();
        server.expect(requestTo("http://foundation/internal/x"))
                .andExpect(header("Idempotency-Key", "key-1"))
                .andExpect(header(ChaosHeaders.TENANT_ID, "tenant-1"))
                .andExpect(header(ChaosHeaders.USER_ID, "alice"))
                .andRespond(withSuccess("{\"code\":\"0\",\"data\":{\"id\":7}}", MediaType.APPLICATION_JSON));

        Map<String, Object> data = new TestClient(rest, fixedToken())
                .post("/internal/x", Map.of(), new ParameterizedTypeReference<>() {
                }, "key-1", "tenant-1", "alice");

        assertEquals(7, ((Number) data.get("id")).intValue());
        server.verify();
    }

    /**
     * 业务错误码交给翻译器，不直接抛出原始 HTTP 异常。
     */
    @Test
    void shouldTranslateBusinessErrorCode() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient rest = builder.build();
        server.expect(requestTo("http://foundation/internal/x"))
                .andRespond(withSuccess("{\"code\":\"DICT_MISSING\",\"message\":\"not found\"}",
                        MediaType.APPLICATION_JSON));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new TestClient(rest, fixedToken())
                        .post("/internal/x", Map.of(), new ParameterizedTypeReference<Map<String, Object>>() {
                        }, "key-1", "tenant-1", "alice"));

        assertEquals("DICT_MISSING:not found", ex.getMessage());
        server.verify();
    }

    /**
     * 401 应刷新一次令牌并重试，重试成功后不再报错。
     */
    @Test
    void shouldRefreshTokenOnceAfterUnauthorized() {
        AtomicInteger issued = new AtomicInteger();
        AtomicInteger invalidated = new AtomicInteger();
        ServiceTokenProvider tokens = new ServiceTokenProvider() {
            @Override
            public String token() {
                return "token-" + issued.incrementAndGet();
            }

            @Override
            public void invalidate() {
                invalidated.incrementAndGet();
            }
        };
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient rest = builder.build();
        server.expect(requestTo("http://foundation/internal/x"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo("http://foundation/internal/x"))
                .andRespond(withSuccess("{\"code\":\"0\",\"data\":{\"id\":1}}", MediaType.APPLICATION_JSON));

        Map<String, Object> data = new TestClient(rest, tokens)
                .post("/internal/x", Map.of(), new ParameterizedTypeReference<>() {
                }, "key-1", "tenant-1", "alice");

        assertEquals(1, ((Number) data.get("id")).intValue());
        assertEquals(1, invalidated.get());
        assertEquals(2, issued.get());
        server.verify();
    }

    /**
     * 401 重试前只使本次携带的旧令牌失效。
     */
    @Test
    void shouldInvalidateOnlyTheRejectedTokenOnUnauthorized() {
        java.util.List<String> invalidated = new java.util.ArrayList<>();
        AtomicInteger issued = new AtomicInteger();
        ServiceTokenProvider tokens = new ServiceTokenProvider() {
            @Override
            public String token() {
                return "token-" + issued.incrementAndGet();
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
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient rest = builder.build();
        server.expect(requestTo("http://foundation/internal/x"))
                .andExpect(header("Authorization", "Bearer token-1"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo("http://foundation/internal/x"))
                .andExpect(header("Authorization", "Bearer token-2"))
                .andRespond(withSuccess("{\"code\":\"0\",\"data\":1}", MediaType.APPLICATION_JSON));

        Integer data = new TestClient(rest, tokens).get("/internal/x", new ParameterizedTypeReference<>() {
        });

        assertEquals(1, data);
        assertEquals(java.util.List.of("token-1"), invalidated);
        server.verify();
    }

    /**
     * 业务 DTO 自带 code 字段时不能被当作信封丢弃其余字段，与 OpenFeign / RestClient 的判定一致。
     */
    @Test
    void shouldNotTreatDtoWithCodeFieldAsResultEnvelope() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient rest = builder.build();
        server.expect(requestTo("http://foundation/internal/dict"))
                .andRespond(withSuccess("{\"code\":\"MALE\",\"label\":\"男\"}", MediaType.APPLICATION_JSON));

        Map<String, Object> dict = new TestClient(rest, fixedToken())
                .get("/internal/dict", new ParameterizedTypeReference<>() {
                });

        assertEquals(Map.of("code", "MALE", "label", "男"), dict);
        server.verify();
    }

    /**
     * 超过响应上限的错误体不解析，按原始 HTTP 异常抛出。
     */
    @Test
    void shouldNotParseErrorBodyBeyondResponseLimit() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient rest = builder.build();
        String padding = "x".repeat(200);
        server.expect(requestTo("http://foundation/internal/x"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"ORDER_INVALID\",\"message\":\"" + padding + "\"}"));
        server.expect(requestTo("http://foundation/internal/x"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"ORDER_INVALID\",\"message\":\"bad\"}"));
        ServiceHttpClient client = new ServiceHttpClient("http://foundation", "test", fixedToken(), rest,
                new ObjectMapper(), 64, (code, message) -> new IllegalStateException(code + ":" + message)) {
        };

        assertThrows(org.springframework.web.client.HttpClientErrorException.class,
                () -> client.get("/internal/x", new ParameterizedTypeReference<Object>() {
                }));
        IllegalStateException small = assertThrows(IllegalStateException.class,
                () -> client.get("/internal/x", new ParameterizedTypeReference<Object>() {
                }));
        assertEquals("ORDER_INVALID:bad", small.getMessage());
        server.verify();
    }

    private static ServiceTokenProvider fixedToken() {
        return new ServiceTokenProvider() {
            @Override
            public String token() {
                return "token";
            }

            @Override
            public void invalidate() {
            }
        };
    }

    private static final class TestClient extends ServiceHttpClient {

        TestClient(RestClient rest, ServiceTokenProvider tokens) {
            super("http://foundation", "test", tokens, rest, new ObjectMapper(), 1024 * 1024,
                    (code, message) -> new IllegalStateException(code + ":" + message));
        }
    }

    @Test
    void postNetworkFailureMustNotReplayEvenWithRequestKey() {
        for (String key : new String[] {null, "", "request-1"}) {
            RestClient.Builder builder = RestClient.builder();
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            RestClient rest = builder.build();
            server.expect(requestTo("http://foundation/internal/x"))
                    .andRespond(request -> { throw new java.io.IOException("response lost after commit"); });
            assertThrows(org.springframework.web.client.ResourceAccessException.class,
                    () -> new TestClient(rest, fixedToken()).post("/internal/x", Map.of(),
                            new ParameterizedTypeReference<Map<String, Object>>() { }, key, null, null));
            server.verify();
        }
    }

    @Test
    void shouldPropagateTraceHeadersOnOutboundRequests() {
        TraceContext.start("0123456789abcdef0123456789abcdef", "0123456789abcdef", "tenant-1", "alice", "order-svc");
        try {
            RestClient.Builder builder = RestClient.builder();
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            RestClient rest = builder.build();
            server.expect(requestTo("http://foundation/internal/ping"))
                    .andExpect(header(ChaosHeaders.TRACE_ID, "0123456789abcdef0123456789abcdef"))
                    .andRespond(withSuccess("{\"code\":\"0\",\"data\":\"pong\"}", MediaType.APPLICATION_JSON));

            String result = new TestClient(rest, fixedToken())
                    .get("/internal/ping", new ParameterizedTypeReference<>() {
                    });

            assertEquals("pong", result);
            server.verify();
        } finally {
            TraceContext.clear();
        }
    }

}
