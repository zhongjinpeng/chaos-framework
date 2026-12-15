package com.chaos.tenant.reactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.tenant.access.RequireTenantAccess;
import com.chaos.tenant.access.TenantAccessAuthorizer;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import reactor.core.publisher.Mono;

/**
 * {@link ReactiveTenantPolicyWebFilter} 单元测试。
 */
class ReactiveTenantPolicyWebFilterTest {

    private final RequestMappingHandlerMapping mapping = mapping();

    private final AtomicBoolean invoked = new AtomicBoolean();

    @Test
    void shouldEnforcePolicyOnAnnotatedController() {
        TenantAccessAuthorizer authorizer = (policy, tenantId) -> "tenant-a".equals(tenantId);

        assertThat(call("/guarded", "tenant-a", authorizer, true)).isNull();
        assertThat(invoked).isTrue();

        assertThat(call("/guarded", "tenant-b", authorizer, true)).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(invoked).isFalse();
    }

    @Test
    void shouldOnlyObserveWhenNotEnforcing() {
        assertThat(call("/guarded", "tenant-b", (policy, tenantId) -> false, false)).isNull();
        assertThat(invoked).isTrue();
    }

    @Test
    void shouldIgnoreUnannotatedAndUnmappedPaths() {
        assertThat(call("/open", "tenant-b", (policy, tenantId) -> false, true)).isNull();
        assertThat(invoked).isTrue();
        assertThat(call("/missing", "tenant-b", (policy, tenantId) -> false, true)).isNull();
        assertThat(invoked).isTrue();
    }

    @Test
    void shouldFailClosedWhenAuthorizerThrows() {
        assertThat(call("/guarded", "tenant-a", (policy, tenantId) -> {
            throw new IllegalStateException("tenant center unavailable");
        }, true)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(invoked).isFalse();
    }

    private HttpStatusCode call(String path, String tenantId, TenantAccessAuthorizer authorizer, boolean enforce) {
        invoked.set(false);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
        new ReactiveTenantPolicyWebFilter(() -> List.of(mapping), authorizer, enforce, null)
                .filter(exchange, ex -> Mono.fromRunnable(() -> invoked.set(true)))
                .contextWrite(ctx -> ctx.put(RequestContextSnapshot.class,
                        new RequestContextSnapshot("t1", "s1", tenantId, "u1", "app")))
                .block();
        return exchange.getResponse().getStatusCode();
    }

    private static RequestMappingHandlerMapping mapping() {
        StaticApplicationContext context = new StaticApplicationContext();
        context.registerSingleton("sampleController", SampleController.class);
        context.refresh();
        RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
        mapping.setApplicationContext(context);
        mapping.afterPropertiesSet();
        return mapping;
    }

    @RestController
    static class SampleController {

        @GetMapping("/guarded")
        @RequireTenantAccess("ENTERPRISE_ONLY")
        public String guarded() {
            return "guarded";
        }

        @GetMapping("/open")
        public String open() {
            return "open";
        }
    }
}
