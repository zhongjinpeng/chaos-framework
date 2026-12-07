package com.chaos.tenant.reactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.tenant.TenantAccessValidator;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * {@link ReactiveTenantAccessWebFilter} 单元测试。
 */
class ReactiveTenantAccessWebFilterTest {

    @Test
    void shouldAllowActiveTenantAndPropagateDescriptorInReactorContext() {
        TenantAccessValidator validator = new TenantAccessValidator(
                id -> new TenantDescriptor(id, TenantStatus.ACTIVE,
                        new TenantPlan("pro", "Pro", null, Map.of("export", 1L)), null),
                true);
        ReactiveTenantAccessWebFilter filter = new ReactiveTenantAccessWebFilter(
                validator, List.of("/actuator/health/**"), null);

        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders").build());
        RequestContextSnapshot snapshot = new RequestContextSnapshot("t1", "s1", "tenant-a", "u1", "app");
        AtomicReference<TenantDescriptor> captured = new AtomicReference<>();
        WebFilterChain chain = ex -> Mono.deferContextual(ctx -> {
            captured.set(ctx.getOrDefault(TenantDescriptor.class, null));
            return Mono.empty();
        });

        filter.filter(exchange, chain)
                .contextWrite(ctx -> ctx.put(RequestContextSnapshot.class, snapshot))
                .block();

        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().tenantId()).isEqualTo("tenant-a");
    }

    @Test
    void shouldDenyMissingOrDisabledTenantAndAllowExcludedPath() {
        TenantAccessValidator validator = new TenantAccessValidator(
                id -> "frozen".equals(id)
                        ? new TenantDescriptor(id, TenantStatus.DISABLED, TenantPlan.empty(), null)
                        : TenantDescriptor.active(id),
                true);
        ReactiveTenantAccessWebFilter filter = new ReactiveTenantAccessWebFilter(
                validator, List.of("/actuator/health/**"), null);

        // 1. 排除路径直接放行
        MockServerWebExchange healthExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/health/readiness").build());
        filter.filter(healthExchange, ex -> Mono.empty()).block();
        assertThat(healthExchange.getResponse().getStatusCode()).isNull();

        // 2. 缺失租户返回 403
        MockServerWebExchange missingExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders").build());
        filter.filter(missingExchange, ex -> Mono.empty()).block();
        assertThat(missingExchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 3. 禁用租户返回 403
        MockServerWebExchange disabledExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders").build());
        disabledExchange.getAttributes().put("com.chaos.web.reactive.requestContext",
                new RequestContextSnapshot("t1", "s1", "frozen", "u1", "app"));
        filter.filter(disabledExchange, ex -> Mono.empty()).block();
        assertThat(disabledExchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
