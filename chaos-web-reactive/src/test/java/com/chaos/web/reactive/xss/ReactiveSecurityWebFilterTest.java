package com.chaos.web.reactive.xss;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

/**
 * 响应式 XSS 过滤器测试：拒绝模式的绕过样本与误报样本、转义模式与 Servlet 栈一致。
 */
class ReactiveSecurityWebFilterTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "<svg/onload=alert(1)>",
            "<img src=x onerror=alert(1)>",
            "<iframe src=//evil>",
            "JaVaScRiPt:alert(1)",
            "java\tscript:alert(1)",
            "&#106;avascript:alert(1)",
            "&#x4A;avascript&colon;alert(1)",
            "\" autofocus onfocus=alert(1) x=\"",
            "< script>alert(1)</script>",
            "data:text/html;base64,PHNjcmlwdD4="
    })
    void rejectModeShouldBlockCommonBypasses(String payload) {
        MockServerWebExchange exchange = exchange(payload);
        AtomicReference<Boolean> invoked = new AtomicReference<>(false);

        new ReactiveSecurityWebFilter().filter(exchange, ex -> {
            invoked.set(true);
            return Mono.empty();
        }).block();

        assertThat(invoked).hasValue(false);
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @ParameterizedTest
    @ValueSource(strings = {"O'Brien", "a & b", "x<3", "1 < 2", "salon=on", "conjavascript", "\"quoted\""})
    void rejectModeShouldAllowOrdinaryText(String value) {
        MockServerWebExchange exchange = exchange(value);
        AtomicReference<Boolean> invoked = new AtomicReference<>(false);

        new ReactiveSecurityWebFilter().filter(exchange, ex -> {
            invoked.set(true);
            return Mono.empty();
        }).block();

        assertThat(invoked).hasValue(true);
        assertThat(exchange.getResponse().getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void escapeModeShouldEscapeQueryFormAndHeadersLikeServletWrapper() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .method(HttpMethod.POST, UriComponentsBuilder.fromUriString("/api/search").queryParam("q", "{q}")
                        .encode().buildAndExpand("<b>O'Brien</b>").toUri())
                .header(HttpHeaders.AUTHORIZATION, "Bearer <raw>")
                .header("X-Note", "<i>")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body("name=%3Cscript%3E"));
        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();

        new ReactiveSecurityWebFilter(ReactiveXssMode.ESCAPE).filter(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        }).block();

        ServerWebExchange downstream = seen.get();
        assertThat(downstream.getRequest().getQueryParams().getFirst("q"))
                .isEqualTo("&lt;b&gt;O&#x27;Brien&lt;/b&gt;");
        assertThat(downstream.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer <raw>");
        assertThat(downstream.getRequest().getHeaders().getFirst("X-Note")).isEqualTo("&lt;i&gt;");
        MultiValueMap<String, String> form = downstream.getFormData().block();
        assertThat(form.getFirst("name")).isEqualTo("&lt;script&gt;");
    }

    private static MockServerWebExchange exchange(String queryValue) {
        URI uri = UriComponentsBuilder.fromUriString("/api/search").queryParam("q", "{q}")
                .encode().buildAndExpand(queryValue).toUri();
        return MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.GET, uri));
    }
}
