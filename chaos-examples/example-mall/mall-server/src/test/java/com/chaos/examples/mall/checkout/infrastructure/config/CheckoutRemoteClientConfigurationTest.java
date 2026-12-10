package com.chaos.examples.mall.checkout.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@link CheckoutRemoteClientConfiguration} 跨服务令牌透传与幂等键注入单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class CheckoutRemoteClientConfigurationTest {

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void shouldForwardInboundBearerTokenAndDeriveIdempotencyKey() {
        CheckoutRemoteClientConfiguration configuration = new CheckoutRemoteClientConfiguration();
        ServiceTokenProvider tokenProvider = configuration.mallServiceTokenProvider();
        ServiceTokenFeignInterceptor interceptor = configuration.mallServiceTokenFeignInterceptor(tokenProvider);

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
    }
}
