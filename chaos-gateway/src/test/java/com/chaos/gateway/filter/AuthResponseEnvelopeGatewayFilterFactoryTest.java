package com.chaos.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link AuthResponseEnvelopeGatewayFilterFactory} 单元测试。
 */
class AuthResponseEnvelopeGatewayFilterFactoryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final AuthResponseEnvelopeGatewayFilterFactory factory =
            new AuthResponseEnvelopeGatewayFilterFactory(objectMapper);

    @Test
    void shouldWrapSuccessfulJsonResponseWithTraceId() {
        GatewayFilter filter = factory.apply(new AuthResponseEnvelopeGatewayFilterFactory.Config());
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/auth/login"));
        exchange.getAttributes().put(ChaosHeaders.TRACE_ID, "trace-123");

        filter.filter(exchange, decorated -> {
            decorated.getResponse().setStatusCode(HttpStatus.OK);
            decorated.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
            byte[] payload = "{\"access_token\":\"tok-1\"}".getBytes(StandardCharsets.UTF_8);
            return decorated.getResponse().writeWith(
                    Mono.just(decorated.getResponse().bufferFactory().wrap(payload)));
        }).block();

        String body = exchange.getResponse().getBodyAsString().block();
        JsonNode json = objectMapper.readTree(body);
        assertThat(json.path("code").asString()).isEqualTo("0");
        assertThat(json.path("message").asString()).isEqualTo("success");
        assertThat(json.path("data").path("access_token").asString()).isEqualTo("tok-1");
        assertThat(json.path("traceId").asString()).isEqualTo("trace-123");
        assertThat(json.path("timestamp").asLong()).isPositive();
    }

    @Test
    void shouldWrapEmpty2xxBodyWithNullData() {
        GatewayFilter filter = factory.apply(new AuthResponseEnvelopeGatewayFilterFactory.Config());
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/auth/logout"));

        filter.filter(exchange, decorated -> {
            decorated.getResponse().setStatusCode(HttpStatus.OK);
            return decorated.getResponse().writeWith(Mono.empty());
        }).block();

        String body = exchange.getResponse().getBodyAsString().block();
        JsonNode json = objectMapper.readTree(body);
        assertThat(json.path("code").asString()).isEqualTo("0");
        assertThat(json.get("data").isNull()).isTrue();
    }

    @Test
    void shouldPassThroughNon2xxErrorResponseUnchanged() {
        GatewayFilter filter = factory.apply(new AuthResponseEnvelopeGatewayFilterFactory.Config());
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/auth/login"));

        filter.filter(exchange, decorated -> {
            decorated.getResponse().setStatusCode(HttpStatus.BAD_REQUEST);
            byte[] payload = "{\"error\":\"invalid_grant\"}".getBytes(StandardCharsets.UTF_8);
            return decorated.getResponse().writeWith(
                    Mono.just(decorated.getResponse().bufferFactory().wrap(payload)));
        }).block();

        assertThat(exchange.getResponse().getBodyAsString().block()).isEqualTo("{\"error\":\"invalid_grant\"}");
    }

    /**
     * 路由过滤器通过 getHeaders() 写入上游响应头，必须真正落到底层响应上。
     */
    @Test
    void shouldKeepUpstreamHeadersForSuccessAndErrorResponses() {
        for (HttpStatus status : new HttpStatus[] {HttpStatus.OK, HttpStatus.BAD_REQUEST}) {
            GatewayFilter filter = factory.apply(new AuthResponseEnvelopeGatewayFilterFactory.Config());
            MockServerWebExchange exchange =
                    MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/auth/login"));
            byte[] payload = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);

            filter.filter(exchange, decorated -> {
                decorated.getResponse().setStatusCode(status);
                decorated.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
                decorated.getResponse().getHeaders().setCacheControl("no-store");
                decorated.getResponse().getHeaders().add("Set-Cookie", "SID=abc; HttpOnly");
                decorated.getResponse().getHeaders().setContentLength(payload.length);
                return decorated.getResponse().writeWith(
                        Mono.just(decorated.getResponse().bufferFactory().wrap(payload)));
            }).block();

            var headers = exchange.getResponse().getHeaders();
            byte[] body = exchange.getResponse().getBodyAsString().block().getBytes(StandardCharsets.UTF_8);
            assertThat(headers.getFirst("Set-Cookie")).isEqualTo("SID=abc; HttpOnly");
            assertThat(headers.getCacheControl()).isEqualTo("no-store");
            assertThat(headers.getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
            assertThat(headers.getContentLength()).isEqualTo(body.length);
        }
    }
}
