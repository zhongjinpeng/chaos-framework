package com.chaos.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

/**
 * {@link OAuth2GrantTypeRestrictionGatewayFilterFactory} 单元测试。
 */
class OAuth2GrantTypeRestrictionGatewayFilterFactoryTest {

    private final OAuth2GrantTypeRestrictionGatewayFilterFactory factory =
            new OAuth2GrantTypeRestrictionGatewayFilterFactory();

    @Test
    void shouldForwardAllowedGrantTypeAndReplayBody() {
        GatewayFilter filter = filterFor(List.of("password", "refresh_token"));
        String form = "grant_type=password&username=alice&password=secret";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form));
        AtomicReference<String> forwardedBody = new AtomicReference<>();
        AtomicReference<Long> forwardedLength = new AtomicReference<>();

        filter.filter(exchange, mutated -> {
            forwardedLength.set(mutated.getRequest().getHeaders().getContentLength());
            return DataBufferUtils.join(mutated.getRequest().getBody())
                    .doOnNext(buf -> {
                        byte[] bytes = new byte[buf.readableByteCount()];
                        buf.read(bytes);
                        DataBufferUtils.release(buf);
                        forwardedBody.set(new String(bytes, StandardCharsets.UTF_8));
                    })
                    .then();
        }).block();

        assertThat(forwardedBody.get()).isEqualTo(form);
        assertThat(forwardedLength.get()).isEqualTo((long) form.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    void shouldRejectDisallowedDuplicateQueryNonPostAndOversizedRequests() {
        GatewayFilter filter = filterFor(List.of("password", "refresh_token"));

        assertRejected(filter,
                MockServerHttpRequest.post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=client_credentials"),
                HttpStatus.BAD_REQUEST, "unsupported_grant_type");

        assertRejected(filter,
                MockServerHttpRequest.post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=password&grant_type=client_credentials"),
                HttpStatus.BAD_REQUEST, "unsupported_grant_type");

        assertRejected(filter,
                MockServerHttpRequest.post("/oauth2/token?grant_type=client_credentials")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=password"),
                HttpStatus.BAD_REQUEST, "invalid_request");

        assertRejected(filter,
                MockServerHttpRequest.get("/oauth2/token").build(),
                HttpStatus.METHOD_NOT_ALLOWED, "invalid_request");

        assertRejected(filter,
                MockServerHttpRequest.post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"grant_type\":\"password\"}"),
                HttpStatus.BAD_REQUEST, "invalid_request");

        assertRejected(filter,
                MockServerHttpRequest.post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=password&pad=" + "a".repeat(20 * 1024)),
                HttpStatus.CONTENT_TOO_LARGE, "invalid_request");

        assertRejected(filter,
                MockServerHttpRequest.post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=%zz"),
                HttpStatus.BAD_REQUEST, "invalid_request");
    }

    @Test
    void shouldFailFastWhenGrantTypesEmpty() {
        OAuth2GrantTypeRestrictionGatewayFilterFactory.Config config =
                new OAuth2GrantTypeRestrictionGatewayFilterFactory.Config();
        assertThatThrownBy(() -> factory.apply(config))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private GatewayFilter filterFor(List<String> grantTypes) {
        OAuth2GrantTypeRestrictionGatewayFilterFactory.Config config =
                new OAuth2GrantTypeRestrictionGatewayFilterFactory.Config();
        config.setGrantTypes(grantTypes);
        return factory.apply(config);
    }

    private static void assertRejected(
            GatewayFilter filter,
            MockServerHttpRequest request,
            HttpStatus expectedStatus,
            String expectedError) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, ex -> {
            throw new AssertionError("Disallowed request must not reach downstream");
        }).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(expectedStatus);
        assertThat(exchange.getResponse().getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"error\":\"" + expectedError + "\"");
    }
}
