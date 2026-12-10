package com.chaos.examples.crm.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@link ExampleCrmConfiguration} 跨服务调用令牌透传与租户治理装配单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ExampleCrmConfigurationTest {

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void shouldProvideRequestBearerTokenForwardingAndTenantStatus() {
        ExampleCrmConfiguration configuration = new ExampleCrmConfiguration();
        RequestBearerTokenProvider tokenProvider = configuration.crmRequestBearerTokenProvider();
        ServiceTokenFeignInterceptor interceptor = configuration.crmServiceTokenFeignInterceptor(tokenProvider);
        TenantStatusProvider tenantStatusProvider = configuration.crmTenantStatusProvider(new MockEnvironment());

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer crm-user-jwt");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        RequestTemplate template = new RequestTemplate();
        interceptor.apply(template);
        assertThat(template.headers().get("Authorization")).containsExactly("Bearer crm-user-jwt");

        assertThat(tenantStatusProvider.get("tenant-crm").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenantStatusProvider.get("tenant-frozen").status()).isEqualTo(TenantStatus.FROZEN);
        assertThat(tenantStatusProvider.get("other").status()).isEqualTo(TenantStatus.UNKNOWN);
        assertThat(configuration.crmDomainEventPublisher(event -> { })).isNotNull();
    }
}
