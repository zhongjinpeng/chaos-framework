package com.chaos.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.gateway.config.ChaosGatewayProperties;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class OAuth2ClientAuthenticationGatewayFilterFactoryTest {

    @Test
    void shouldReplaceCallerAuthorizationWithSelectedClientCredentials() {
        OAuth2ClientAuthenticationGatewayFilterFactory factory = factory(
                "web", "web-client", "secret:value");
        OAuth2ClientAuthenticationGatewayFilterFactory.Config config =
                new OAuth2ClientAuthenticationGatewayFilterFactory.Config();
        config.setRegistration("web");
        GatewayFilter filter = factory.apply(config);
        ServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/web/token")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer caller-token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=password&username=alice&password=p"));
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();

        filter.filter(exchange, nextExchange -> {
            forwarded.set(nextExchange);
            return Mono.empty();
        }).block();

        String expected = "Basic " + Base64.getEncoder().encodeToString(
                "web-client:secret%3Avalue".getBytes(StandardCharsets.UTF_8));
        assertThat(forwarded.get().getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .isEqualTo(expected);
        // 网关读取过表单体后必须原样转发给授权服务器。
        String forwardedBody = forwarded.get().getRequest().getBody()
                .map(buffer -> buffer.toString(StandardCharsets.UTF_8))
                .reduce(String::concat)
                .block();
        assertThat(forwardedBody).isEqualTo("grant_type=password&username=alice&password=p");
    }

    /**
     * 回归：过滤器曾对任何请求注入保密客户端凭据，匿名调用方可以用 client_credentials 直接换取客户端 token。
     */
    @Test
    void shouldRejectClientCredentialsGrantByDefault() {
        GatewayFilter filter = webFilter();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/web/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=client_credentials&scope=internal"));

        filter.filter(exchange, next -> {
            throw new AssertionError("client_credentials must not reach the authorization server");
        }).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /**
     * grant_type 缺失或在查询参数与表单体中出现两个不同取值时拒绝，防止用参数污染绕过检查。
     */
    @Test
    void shouldRejectMissingOrConflictingGrantType() {
        GatewayFilter filter = webFilter();
        MockServerWebExchange missing = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/web/token").build());
        MockServerWebExchange conflicting = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/web/token?grant_type=password")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=client_credentials"));

        filter.filter(missing, next -> Mono.error(new AssertionError("must be rejected"))).block();
        filter.filter(conflicting, next -> Mono.error(new AssertionError("must be rejected"))).block();

        assertThat(missing.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(conflicting.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private static GatewayFilter webFilter() {
        OAuth2ClientAuthenticationGatewayFilterFactory.Config config =
                new OAuth2ClientAuthenticationGatewayFilterFactory.Config();
        config.setRegistration("web");
        return factory("web", "web-client", "secret").apply(config);
    }

    @Test
    void shouldRejectUnknownClientRegistrationWithoutLeakingConfiguredSecret() {
        OAuth2ClientAuthenticationGatewayFilterFactory factory = factory(
                "management", "management", "server-secret");
        OAuth2ClientAuthenticationGatewayFilterFactory.Config config =
                new OAuth2ClientAuthenticationGatewayFilterFactory.Config();
        config.setRegistration("web");

        assertThatThrownBy(() -> factory.apply(config))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("chaos.gateway.oauth2-clients.web")
                .hasMessageNotContaining("server-secret");
    }

    private static OAuth2ClientAuthenticationGatewayFilterFactory factory(
            String registration,
            String clientId,
            String clientSecret) {
        ChaosGatewayProperties.OAuth2Client client = new ChaosGatewayProperties.OAuth2Client();
        client.setClientId(clientId);
        client.setClientSecret(clientSecret);
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.setOauth2Clients(Map.of(registration, client));
        return new OAuth2ClientAuthenticationGatewayFilterFactory(properties);
    }
}
