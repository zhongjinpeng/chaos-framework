package com.chaos.examples.mall.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@link ExampleMallConfiguration} 跨服务令牌透传与租户状态装配单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ExampleMallConfigurationTest {

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void shouldForwardInboundBearerTokenAndResolveTenantStatus() {
        ExampleMallConfiguration configuration = new ExampleMallConfiguration();
        ServiceTokenProvider tokenProvider = configuration.mallServiceTokenProvider();
        ServiceTokenFeignInterceptor interceptor = configuration.mallServiceTokenFeignInterceptor(tokenProvider);
        TenantStatusProvider tenantStatusProvider = configuration.mallTenantStatusProvider();

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer mall-jwt-token");
        request.addHeader("Idempotency-Key", "checkout-001");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        RequestTemplate template = new RequestTemplate();
        template.method(feign.Request.HttpMethod.POST);
        interceptor.apply(template);
        configuration.mallIdempotencyFeignInterceptor().apply(template);
        assertThat(template.headers().get("Authorization")).containsExactly("Bearer mall-jwt-token");
        assertThat(template.headers().get("Idempotency-Key")).containsExactly("mall-checkout-001");

        assertThat(tenantStatusProvider.get("tenant-a").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenantStatusProvider.get("tenant-frozen").status()).isEqualTo(TenantStatus.FROZEN);
        assertThat(tenantStatusProvider.get("tenant-unknown").status()).isEqualTo(TenantStatus.UNKNOWN);
    }
}
