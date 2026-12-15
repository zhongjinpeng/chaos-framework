package com.chaos.security.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.config.ChaosSecurityProperties;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * {@link ServiceDelegationFilter} 单元测试。
 */
class ServiceDelegationFilterTest {

    private final ServiceDelegationFilter filter = new ServiceDelegationFilter(
            "internal.delegate",
            Map.of("gateway-client", new ServiceDelegationFilter.Caller("gateway", List.of("/internal/orders"))),
            "X-Delegated-Tenant",
            "X-Delegated-User",
            16);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldRejectMissingOrUnscopedAuthenticationWith401() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/internal/orders"), response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);

        BearerTokenAuthentication unscoped = bearerAuth("gateway-client", List.of("other.scope"));
        SecurityContextHolder.getContext().setAuthentication(unscoped);
        MockHttpServletResponse unscopedResponse = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/internal/orders"), unscopedResponse, new MockFilterChain());
        assertThat(unscopedResponse.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
    }

    @Test
    void shouldRejectUntrustedCallerBadHeadersDisallowedPathAndLargeBody() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(bearerAuth("unknown-client", List.of("internal.delegate")));
        MockHttpServletResponse unknownCallerResp = new MockHttpServletResponse();
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/internal/orders");
        req.addHeader("X-Delegated-Tenant", "tenant-a");
        req.addHeader("X-Delegated-User", "u-1");
        filter.doFilter(req, unknownCallerResp, new MockFilterChain());
        assertThat(unknownCallerResp.getStatus()).isEqualTo(HttpServletResponse.SC_FORBIDDEN);

        SecurityContextHolder.getContext().setAuthentication(bearerAuth("gateway-client", List.of("internal.delegate")));
        MockHttpServletRequest wrongPath = new MockHttpServletRequest("GET", "/internal/admin");
        wrongPath.addHeader("X-Delegated-Tenant", "tenant-a");
        wrongPath.addHeader("X-Delegated-User", "u-1");
        MockHttpServletResponse wrongPathResp = new MockHttpServletResponse();
        filter.doFilter(wrongPath, wrongPathResp, new MockFilterChain());
        assertThat(wrongPathResp.getStatus()).isEqualTo(HttpServletResponse.SC_FORBIDDEN);

        MockHttpServletRequest largeBody = new MockHttpServletRequest("POST", "/internal/orders/create");
        largeBody.addHeader("X-Delegated-Tenant", "tenant-a");
        largeBody.addHeader("X-Delegated-User", "u-1");
        largeBody.setContent("01234567890123456789".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse largeResp = new MockHttpServletResponse();
        filter.doFilter(largeBody, largeResp, new MockFilterChain());
        assertThat(largeResp.getStatus()).isEqualTo(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
    }

    @Test
    void shouldDelegateLoginUserAndRestorePreviousAuthentication() throws Exception {
        BearerTokenAuthentication original = bearerAuth("gateway-client", List.of("internal.delegate"));
        SecurityContextHolder.getContext().setAuthentication(original);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/orders/create");
        request.addHeader("X-Delegated-Tenant", "tenant-a");
        request.addHeader("X-Delegated-User", "1001");
        request.setContent("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<Authentication> insideChain = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) ->
                insideChain.set(SecurityContextHolder.getContext().getAuthentication()));

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
        assertThat(insideChain.get()).isNotNull();
        assertThat(insideChain.get().getPrincipal()).isInstanceOfSatisfying(LoginUser.class, user -> {
            assertThat(user.userId()).isEqualTo("1001");
            assertThat(user.tenantId()).isEqualTo("tenant-a");
        });
        assertThat(insideChain.get().getDetails()).isEqualTo("gateway");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(original);

        assertThatThrownBy(() -> new ServiceDelegationFilter.Caller(" ", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static BearerTokenAuthentication bearerAuth(String clientId, List<String> scopes) {
        OAuth2AccessToken token = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "svc-token",
                Instant.now(),
                Instant.now().plusSeconds(60),
                SetOfScopes(scopes));
        OAuth2AuthenticatedPrincipal principal = new org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal(
                clientId, Map.of("client_id", clientId), List.of());
        return new BearerTokenAuthentication(principal, token, List.of());
    }

    private static java.util.Set<String> SetOfScopes(List<String> scopes) {
        return java.util.Set.copyOf(scopes);
    }

    /**
     * 回归：前缀曾按字符串 startsWith 匹配，/internal/orders 会放行 /internal/orders-admin。
     */
    @Test
    void callerPathPrefixShouldMatchWholeSegmentsAndRejectAmbiguousPaths() {
        ServiceDelegationFilter.Caller caller = new ServiceDelegationFilter.Caller("order", java.util.List.of("/internal/orders"));

        org.assertj.core.api.Assertions.assertThat(caller.allows("/internal/orders")).isTrue();
        org.assertj.core.api.Assertions.assertThat(caller.allows("/internal/orders/1")).isTrue();
        org.assertj.core.api.Assertions.assertThat(caller.allows("/internal/orders-admin")).isFalse();
        org.assertj.core.api.Assertions.assertThat(caller.allows("/internal/orders/../admin")).isFalse();
        org.assertj.core.api.Assertions.assertThat(caller.allows("/internal/orders//x")).isFalse();
    }

    @Test
    void shouldSyncMdcAndRequestAttributesAndSupportOptionalRequireOperatorAndPathPatterns() throws Exception {
        ServiceDelegationFilter tenantOnlyFilter = new ServiceDelegationFilter(
                "internal.delegate",
                Map.of("gateway-client", new ServiceDelegationFilter.Caller("gateway", List.of("/internal/orders"))),
                "X-Delegated-Tenant",
                "X-Delegated-User",
                64,
                false,
                List.of("/internal/**"));

        // 非 /internal/** 路径由 shouldNotFilter 直接跳过
        MockHttpServletRequest publicReq = new MockHttpServletRequest("GET", "/api/orders");
        MockHttpServletResponse publicResp = new MockHttpServletResponse();
        AtomicReference<Boolean> bypassed = new AtomicReference<>(false);
        tenantOnlyFilter.doFilter(publicReq, publicResp, (req, res) -> bypassed.set(true));
        assertThat(bypassed.get()).isTrue();
        assertThat(publicResp.getStatus()).isEqualTo(200);

        // requireOperator=false 时可不传操作人头，自动同步租户到 RequestContext、MDC 和 RequestContextAttributes
        SecurityContextHolder.getContext().setAuthentication(bearerAuth("gateway-client", List.of("internal.delegate")));
        MockHttpServletRequest internalReq = new MockHttpServletRequest("POST", "/internal/orders/batch");
        internalReq.addHeader("X-Delegated-Tenant", "tenant-bg");
        MockHttpServletResponse internalResp = new MockHttpServletResponse();
        AtomicReference<String> seenMdcTenant = new AtomicReference<>();
        AtomicReference<Object> seenAttrTenant = new AtomicReference<>();
        AtomicReference<String> seenCaller = new AtomicReference<>();

        tenantOnlyFilter.doFilter(internalReq, internalResp, (req, res) -> {
            seenMdcTenant.set(org.slf4j.MDC.get("tenantId"));
            seenAttrTenant.set(req.getAttribute(com.chaos.core.context.RequestContextAttributes.TENANT_ID));
            seenCaller.set(ServiceCaller.required());
            ServiceCaller.requireTenant("tenant-bg");
        });

        assertThat(internalResp.getStatus()).isEqualTo(200);
        assertThat(seenMdcTenant.get()).isEqualTo("tenant-bg");
        assertThat(seenAttrTenant.get()).isEqualTo("tenant-bg");
        assertThat(seenCaller.get()).isEqualTo("gateway");
        assertThat(org.slf4j.MDC.get("tenantId")).isNull();
        assertThat(internalReq.getAttribute(com.chaos.core.context.RequestContextAttributes.TENANT_ID)).isNull();
    }

    /**
     * 缺少 grant type 的 JWT 不是纯服务令牌，与 ServiceTokenGuard 口径一致。
     */
    @Test
    void shouldRejectJwtWithoutClientCredentialsGrantType() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(jwtAuth(Map.of(
                "client_id", "gateway-client", "scope", "internal.delegate")));
        MockHttpServletResponse missingGrant = new MockHttpServletResponse();
        filter.doFilter(delegatedRequest(), missingGrant, new MockFilterChain());
        assertThat(missingGrant.getStatus()).isEqualTo(HttpServletResponse.SC_FORBIDDEN);

        SecurityContextHolder.getContext().setAuthentication(jwtAuth(Map.of(
                "client_id", "gateway-client", "scope", "internal.delegate", "grantType", "password")));
        MockHttpServletResponse passwordGrant = new MockHttpServletResponse();
        filter.doFilter(delegatedRequest(), passwordGrant, new MockFilterChain());
        assertThat(passwordGrant.getStatus()).isEqualTo(HttpServletResponse.SC_FORBIDDEN);

        SecurityContextHolder.getContext().setAuthentication(jwtAuth(Map.of(
                "client_id", "gateway-client", "scope", "internal.delegate", "grantType", "client_credentials")));
        MockHttpServletResponse serviceGrant = new MockHttpServletResponse();
        filter.doFilter(delegatedRequest(), serviceGrant, new MockFilterChain());
        assertThat(serviceGrant.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
    }

    /**
     * 未配置路径前缀的调用方不能访问任何路径；显式配置 / 才放行全部路径。
     */
    @Test
    void callerWithoutPathPrefixesShouldBeDeniedEverything() {
        assertThat(new ServiceDelegationFilter.Caller("order", List.of()).allows("/internal/orders")).isFalse();
        assertThat(new ServiceDelegationFilter.Caller("order", null).allows("/internal/orders")).isFalse();
        assertThat(new ServiceDelegationFilter.Caller("order", List.of("/")).allows("/internal/orders")).isTrue();
    }

    /**
     * 自动装配配置里调用方未配置 path-prefixes 时启动期失败，而不是静默放行全部路径。
     */
    @Test
    void propertiesShouldRejectCallerWithoutPathPrefixes() {
        ChaosSecurityProperties.ServiceDelegation delegation = new ChaosSecurityProperties.ServiceDelegation();
        ChaosSecurityProperties.CallerRule rule = new ChaosSecurityProperties.CallerRule();
        delegation.setCallers(Map.of("gateway-client", rule));

        assertThatThrownBy(delegation::toCallerMap)
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("gateway-client");

        rule.setPathPrefixes(List.of("/internal/orders"));
        delegation.setCallers(Map.of("gateway-client", rule));
        assertThat(delegation.toCallerMap()).containsKey("gateway-client");
    }

    private static MockHttpServletRequest delegatedRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/internal/orders");
        request.addHeader("X-Delegated-Tenant", "tenant-a");
        request.addHeader("X-Delegated-User", "u-1");
        return request;
    }

    private static JwtAuthenticationToken jwtAuth(Map<String, Object> claims) {
        Jwt jwt = Jwt.withTokenValue("svc-jwt")
                .header("alg", "RS256")
                .subject("gateway-client")
                .claims(values -> values.putAll(claims))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60))
                .build();
        return new JwtAuthenticationToken(jwt, List.of());
    }
}
