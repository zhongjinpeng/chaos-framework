package com.chaos.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.tenant.TenantAccessValidator;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Gateway 租户状态治理过滤器测试。
 */
class TenantGatewayFilterTest {

    /**
     * 冻结租户应返回 403。
     */
    @Test
    void shouldRejectFrozenTenant() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        TenantAccessValidator validator = new TenantAccessValidator(tenantId -> new TenantDescriptor(
                tenantId,
                TenantStatus.FROZEN,
                TenantPlan.empty(),
                TenantIsolationMode.SHARED_SCHEMA
        ), true);
        TenantGatewayFilter filter = new TenantGatewayFilter(properties, validator);
        MockServerWebExchange exchange = exchange("/api/orders", "tenant-a");

        StepVerifier.create(filter.filter(exchange, chain -> Mono.empty())).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"code\":\"COMMON_FORBIDDEN\"");
    }

    /**
     * 正常租户应继续透传给下游。
     */
    @Test
    void shouldAllowActiveTenant() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        TenantAccessValidator validator = new TenantAccessValidator(TenantDescriptor::active, true);
        TenantGatewayFilter filter = new TenantGatewayFilter(properties, validator);
        MockServerWebExchange exchange = exchange("/api/orders", "tenant-a");

        StepVerifier.create(filter.filter(exchange, chain -> {
            assertThat(exchange.getRequest().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("tenant-a");
            exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
            return Mono.empty();
        })).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /**
     * 白名单路径应跳过租户状态校验。
     */
    @Test
    void shouldSkipWhitelist() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        TenantAccessValidator validator = new TenantAccessValidator(tenantId -> TenantDescriptor.unknown(tenantId), true);
        TenantGatewayFilter filter = new TenantGatewayFilter(properties, validator);
        MockServerWebExchange exchange = exchange("/actuator/health", "");

        StepVerifier.create(filter.filter(exchange, chain -> {
            exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
            return Mono.empty();
        })).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /**
     * 已认证租户与客户端自定义租户头不一致时必须返回 403，防止跨租户冒充。
     */
    @Test
    void shouldRejectTenantMismatchWithAuthenticatedTenant() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.getTenant().setHeaderName("X-Tenant-Code");
        TenantAccessValidator validator = new TenantAccessValidator(TenantDescriptor::active, true);
        TenantGatewayFilter filter = new TenantGatewayFilter(properties, validator);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header("X-Tenant-Code", "tenant-b"));
        exchange.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_TENANT_ID, "tenant-a");

        StepVerifier.create(filter.filter(exchange, chain -> {
            exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
            return Mono.empty();
        })).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /**
     * 已认证请求未显式声明租户时应使用 token 中的租户。
     */
    @Test
    void shouldUseAuthenticatedTenantWhenHeaderMissing() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        TenantAccessValidator validator = new TenantAccessValidator(TenantDescriptor::active, true);
        TenantGatewayFilter filter = new TenantGatewayFilter(properties, validator);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders"));
        exchange.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_TENANT_ID, "tenant-a");

        StepVerifier.create(filter.filter(exchange, next -> {
            assertThat(next.getRequest().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("tenant-a");
            return Mono.empty();
        })).verifyComplete();
    }

    /**
     * 回归：已认证但 token 没有租户 claim 的请求，曾经可以通过租户请求头自选任意 ACTIVE 租户并透传给下游。
     */
    @Test
    void shouldRejectTenantSelectionByAuthenticatedPrincipalWithoutTenantClaim() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        TenantAccessValidator validator = new TenantAccessValidator(TenantDescriptor::active, true);
        TenantGatewayFilter filter = new TenantGatewayFilter(properties, validator);
        MockServerWebExchange exchange = exchange("/api/orders", "tenant-victim");
        GatewayExchangeAttributes.markAuthenticated(exchange);
        exchange.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_USER_ID, "platform-admin");

        StepVerifier.create(filter.filter(exchange, chain -> {
            exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
            return Mono.empty();
        })).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /**
     * 显式开启 allow-authenticated-tenant-selection 后，平台用户可以选择租户。
     */
    @Test
    void shouldAllowAuthenticatedTenantSelectionWhenExplicitlyEnabled() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.getTenant().setAllowAuthenticatedTenantSelection(true);
        TenantAccessValidator validator = new TenantAccessValidator(TenantDescriptor::active, true);
        TenantGatewayFilter filter = new TenantGatewayFilter(properties, validator);
        MockServerWebExchange exchange = exchange("/api/orders", "tenant-b");
        GatewayExchangeAttributes.markAuthenticated(exchange);

        StepVerifier.create(filter.filter(exchange, next -> {
            assertThat(next.getRequest().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("tenant-b");
            return Mono.empty();
        })).verifyComplete();
    }

    @Test
    void shouldReportLowCardinalityTenantDeniedMetrics() {
        List<String> recorded = new ArrayList<>();
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        TenantAccessValidator validator = new TenantAccessValidator(tenantId -> new TenantDescriptor(
                tenantId,
                TenantStatus.FROZEN,
                TenantPlan.empty(),
                TenantIsolationMode.SHARED_SCHEMA
        ), true);
        TenantGatewayFilter filter = new TenantGatewayFilter(
                properties,
                validator,
                null,
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)));

        // missing
        StepVerifier.create(filter.filter(exchange("/api/orders", ""), chain -> Mono.empty())).verifyComplete();
        // frozen
        StepVerifier.create(filter.filter(exchange("/api/orders", "tenant-frozen"), chain -> Mono.empty())).verifyComplete();
        // mismatch
        MockServerWebExchange mismatch = exchange("/api/orders", "tenant-b");
        mismatch.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_TENANT_ID, "tenant-a");
        StepVerifier.create(filter.filter(mismatch, chain -> Mono.empty())).verifyComplete();
        // selection-denied
        MockServerWebExchange selectionDenied = exchange("/api/orders", "tenant-b");
        GatewayExchangeAttributes.markAuthenticated(selectionDenied);
        StepVerifier.create(filter.filter(selectionDenied, chain -> Mono.empty())).verifyComplete();

        assertThat(recorded).containsExactly(
                ChaosMeterNames.TENANT_DENIED + ":source,gateway,reason,missing",
                ChaosMeterNames.TENANT_DENIED + ":source,gateway,reason,frozen",
                ChaosMeterNames.TENANT_DENIED + ":source,gateway,reason,mismatch",
                ChaosMeterNames.TENANT_DENIED + ":source,gateway,reason,selection-denied");
    }

    private MockServerWebExchange exchange(String path, String tenantId) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path)
                .header("X-Forwarded-For", "10.0.0.1")
                .header("X-Tenant-Id", tenantId));
    }

    /**
     * 匿名请求的租户头只是“选择的租户”，不能写成已认证租户（否则可满足灰度/ABAC 的租户条件）。
     */
    @Test
    void shouldRecordAnonymousTenantAsSelectedNotAuthenticated() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        TenantGatewayFilter filter = new TenantGatewayFilter(properties,
                new TenantAccessValidator(TenantDescriptor::active, true));
        MockServerWebExchange exchange = exchange("/api/orders", "tenant-vip");

        StepVerifier.create(filter.filter(exchange, next -> Mono.empty())).verifyComplete();

        assertThat(GatewayExchangeAttributes.authenticatedTenantId(exchange)).isEmpty();
        assertThat(GatewayExchangeAttributes.selectedTenantId(exchange)).isEqualTo("tenant-vip");
    }
}
