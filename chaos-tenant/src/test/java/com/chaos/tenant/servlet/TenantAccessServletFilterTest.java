package com.chaos.tenant.servlet;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContext;
import com.chaos.tenant.NoopTenantStatusProvider;
import com.chaos.tenant.TenantAccessValidator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 过滤器提前拒绝时也返回框架语义错误码。 */
class TenantAccessServletFilterTest {
    @Test
    void missingTenantReturnsSemanticForbiddenCodeAndStopsChain() throws Exception {
        RequestContext.clear();
        var filter = new TenantAccessServletFilter(
                new TenantAccessValidator(new NoopTenantStatusProvider(), true), List.of());
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(), response,
                (request, ignored) -> { throw new AssertionError("denied request reached chain"); });
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
                .contains("\"code\":\"COMMON_FORBIDDEN\"")
                .contains("\"traceId\"")
                .contains("\"timestamp\"");
    }

    /**
     * 回归：排除路径曾直接匹配原始 URI，路径穿越写法可能命中排除规则而跳过租户校验。
     */
    @Test
    void ambiguousPathMustNotMatchExcludedPattern() {
        var filter = new TenantAccessServletFilter(
                new TenantAccessValidator(new NoopTenantStatusProvider(), true), List.of("/actuator/health/**"));

        assertThat(filter.shouldNotFilter(request("/actuator/health/liveness"))).isTrue();
        assertThat(filter.shouldNotFilter(request("/actuator/health/..;/../api/orders"))).isFalse();
        assertThat(filter.shouldNotFilter(request("/actuator/health/../../api/orders"))).isFalse();
        assertThat(filter.shouldNotFilter(request("/actuator/health/%2e%2e/api/orders"))).isFalse();
    }

    /**
     * 配置 context-path 时，排除规则按应用内路径匹配。
     */
    @Test
    void excludedPatternShouldIgnoreContextPath() {
        var filter = new TenantAccessServletFilter(
                new TenantAccessValidator(new NoopTenantStatusProvider(), true), List.of("/actuator/health/**"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/svc/actuator/health/liveness");
        request.setContextPath("/svc");

        assertThat(filter.shouldNotFilter(request)).isTrue();
    }

    private static MockHttpServletRequest request(String uri) {
        return new MockHttpServletRequest("GET", uri);
    }
}
