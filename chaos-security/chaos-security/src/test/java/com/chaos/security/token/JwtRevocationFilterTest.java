package com.chaos.security.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.audit.AuditAction;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.config.ChaosSecurityProperties;
import com.chaos.test.audit.CapturingAuditEventPublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * JWT 撤销检查过滤器测试。
 */
class JwtRevocationFilterTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    /**
     * 已撤销 token 返回 401 JSON 错误体。
     */
    @Test
    void shouldWriteJsonBodyAndPublishMetricAndAuditWhenRevoked() throws Exception {
        CapturingAuditEventPublisher auditPublisher = new CapturingAuditEventPublisher();
        List<String> recorded = new ArrayList<>();
        Jwt jwt = new Jwt("t", Instant.now(), Instant.now().plusSeconds(60),
                Map.of("alg", "RS256"), Map.of("sub", "1001", "tenantId", "tenant-a"));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        MockHttpServletResponse response = new MockHttpServletResponse();
        new JwtRevocationFilter(
                service(true, null),
                new ChaosSecurityProperties(),
                auditPublisher,
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)))
                .doFilter(new MockHttpServletRequest("GET", "/api/orders"), response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("\"code\":\"COMMON_UNAUTHORIZED\"");
        assertThat(response.getHeader("WWW-Authenticate")).contains("invalid_token");
        assertThat(recorded).containsExactly(ChaosMeterNames.SECURITY_TOKEN_REVOKED + ":source,resource-server");
        assertThat(auditPublisher.events()).singleElement().satisfies(event -> {
            assertThat(event.action()).isEqualTo(AuditAction.AUTH_TOKEN_REVOKE);
            assertThat(event.principalId()).isEqualTo("1001");
            assertThat(event.tenantId()).isEqualTo("tenant-a");
        });
    }

    /**
     * 撤销服务异常且未开启 fail-open 时返回 503，不能放行。
     */
    @Test
    void shouldFailClosedWhenRevocationServiceFails() throws Exception {
        AtomicBoolean invoked = new AtomicBoolean();
        MockHttpServletResponse response = run(
                service(false, new IllegalStateException("redis down")), new ChaosSecurityProperties(), invoked);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("\"code\":\"COMMON_SERVICE_UNAVAILABLE\"");
        assertThat(invoked).isFalse();
    }

    /**
     * 显式开启 fail-open 时撤销服务异常应放行。
     */
    @Test
    void shouldFailOpenWhenConfigured() throws Exception {
        ChaosSecurityProperties properties = new ChaosSecurityProperties();
        properties.getJwt().setRevocationFailOpen(true);
        AtomicBoolean invoked = new AtomicBoolean();

        run(service(false, new IllegalStateException("redis down")), properties, invoked);

        assertThat(invoked).isTrue();
    }

    private MockHttpServletResponse run(
            JwtRevocationService service,
            ChaosSecurityProperties properties,
            AtomicBoolean invoked) throws Exception {
        Jwt jwt = new Jwt("t", Instant.now(), Instant.now().plusSeconds(60), Map.of("alg", "RS256"), Map.of("sub", "1"));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        MockHttpServletResponse response = new MockHttpServletResponse();
        new JwtRevocationFilter(service, properties).doFilter(new MockHttpServletRequest(), response,
                new MockFilterChain() {
                    @Override
                    public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse res) {
                        invoked.set(true);
                    }
                });
        return response;
    }

    private JwtRevocationService service(boolean revoked, RuntimeException failure) {
        return new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                if (failure != null) {
                    throw failure;
                }
                return revoked;
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };
    }
}
