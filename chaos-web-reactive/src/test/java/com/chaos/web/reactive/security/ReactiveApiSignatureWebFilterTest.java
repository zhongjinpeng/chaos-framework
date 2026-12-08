package com.chaos.web.reactive.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.signature.ApiCredential;
import com.chaos.security.api.signature.ApiSignatureVerifier;
import com.chaos.security.api.signature.ApiSignatures;
import com.chaos.security.api.signature.InMemoryNonceStore;
import com.chaos.security.api.signature.NonceStore;
import com.chaos.security.api.signature.StaticApiCredentialProvider;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * {@link ReactiveApiSignatureWebFilter} 单元测试。
 */
class ReactiveApiSignatureWebFilterTest {

    private final AtomicReference<LoginUser> user = new AtomicReference<>();

    private final AtomicReference<String> receivedBody = new AtomicReference<>();

    @Test
    void shouldAuthenticateSignedRequestKeepBodyAndRejectReplay() {
        ReactiveApiSignatureWebFilter filter = filter(new InMemoryNonceStore(), 1024);

        assertThat(call(filter, "/open/orders", "{\"a\":1}", "{\"a\":1}", "nonce-0001")).isNull();
        assertThat(user.get().userId()).isEqualTo("app:partner");
        assertThat(user.get().tenantId()).isEqualTo("tenant-p");
        assertThat(user.get().permissions()).containsExactly("order:create");
        assertThat(receivedBody).hasValue("{\"a\":1}");

        assertThat(call(filter, "/open/orders", "{\"a\":1}", "{\"a\":1}", "nonce-0001"))
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(user).hasValue(null);
    }

    @Test
    void shouldRejectTamperedOversizedOrUnsignedRequest() {
        ReactiveApiSignatureWebFilter filter = filter(new InMemoryNonceStore(), 16);
        assertThat(call(filter, "/open/orders", "signed", "tampered", "nonce-0002")).isEqualTo(HttpStatus.UNAUTHORIZED);
        String large = "x".repeat(17);
        assertThat(call(filter, "/open/orders", large, large, "nonce-0003")).isEqualTo(HttpStatus.UNAUTHORIZED);

        MockServerWebExchange unsigned = MockServerWebExchange.from(MockServerHttpRequest.get("/open/orders").build());
        filter.filter(unsigned, ex -> Mono.empty()).block();
        assertThat(unsigned.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void shouldFailClosedWhenNonceStoreUnavailable() {
        NonceStore broken = (appKey, nonce, ttl) -> {
            throw new IllegalStateException("redis down");
        };
        assertThat(call(filter(broken, 1024), "/open/orders", "b", "b", "nonce-0004"))
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(user).hasValue(null);
    }

    @Test
    void shouldLeaveOtherPathsToBearerAuthentication() {
        assertThat(call(filter(new InMemoryNonceStore(), 1024), "/api/orders", "b", "b", "nonce-0005"))
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(user).hasValue(null);
    }

    /**
     * 经过签名过滤器与已启用的 Bearer 过滤器，模拟真实链路。
     */
    private HttpStatusCode call(
            ReactiveApiSignatureWebFilter filter, String path, String signedBody, String sentBody, String nonce) {
        user.set(null);
        receivedBody.set(null);
        String timestamp = String.valueOf(System.currentTimeMillis());
        String signature = ApiSignatures.sign("s3cret", ApiSignatures.canonicalString("POST", path, "b=2&a=1", "partner",
                timestamp, nonce, ApiSignatures.sha256Hex(signedBody.getBytes(StandardCharsets.UTF_8))));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path + "?b=2&a=1")
                .header(ChaosHeaders.APP_KEY, "partner")
                .header(ChaosHeaders.TIMESTAMP, timestamp)
                .header(ChaosHeaders.NONCE, nonce)
                .header(ChaosHeaders.SIGNATURE, signature)
                .body(sentBody));
        ChaosWebReactiveProperties properties = new ChaosWebReactiveProperties();
        properties.getSecurity().setEnabled(true);
        ReactiveBearerAuthenticationWebFilter bearer =
                new ReactiveBearerAuthenticationWebFilter(properties, null, null, null, null);
        filter.filter(exchange, signed -> bearer.filter(signed, ex -> ReactiveSecurityContext.currentUser()
                .doOnNext(user::set)
                .then(DataBufferUtils.join(ex.getRequest().getBody()))
                .doOnNext(buffer -> receivedBody.set(buffer.toString(StandardCharsets.UTF_8)))
                .then())).block();
        return exchange.getResponse().getStatusCode();
    }

    private static ReactiveApiSignatureWebFilter filter(NonceStore nonceStore, long maxBodyBytes) {
        return new ReactiveApiSignatureWebFilter(new ApiSignatureVerifier(
                new StaticApiCredentialProvider(List.of(
                        new ApiCredential("partner", "s3cret", "tenant-p", Set.of("order:create"), true))),
                nonceStore, Duration.ofMinutes(5), Clock.systemUTC()),
                List.of("/open/**"), maxBodyBytes, null, null);
    }
}
