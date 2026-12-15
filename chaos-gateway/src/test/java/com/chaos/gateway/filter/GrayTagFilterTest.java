package com.chaos.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.gateway.config.ChaosGatewayProperties;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * {@link GrayTagFilter} 灰度标签防伪与规则打标单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class GrayTagFilterTest {

    @Test
    void shouldStripClientGrayHeaderWhenGrayDisabled() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.setGrayEnabled(false);
        GrayTagFilter filter = new GrayTagFilter(properties);
        assertThat(filter.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 45);

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(ChaosHeaders.GRAY_TAG, "canary-spoof")
                        .build());
        AtomicReference<String> downstreamGray = new AtomicReference<>();

        StepVerifier.create(filter.filter(exchange, next -> {
            downstreamGray.set(next.getRequest().getHeaders().getFirst(ChaosHeaders.GRAY_TAG));
            return Mono.empty();
        })).verifyComplete();

        assertThat(downstreamGray.get()).isNull();
        assertThat(GatewayExchangeAttributes.grayTag(exchange)).isEmpty();
    }

    @Test
    void shouldStripUntrustedExternalGrayHeaderByDefaultAndMatchRule() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.setGrayEnabled(true);

        ChaosGatewayProperties.GrayRule canaryRule = new ChaosGatewayProperties.GrayRule();
        canaryRule.setId("vip-tenant-canary");
        canaryRule.setTag("canary-v2");
        canaryRule.setPathPattern("/api/orders/**");
        canaryRule.setTenants(List.of("tenant-vip"));
        canaryRule.setUsers(List.of("1001"));
        canaryRule.setHeaders(Map.of("X-Channel", "beta"));
        properties.getGray().setRules(List.of(canaryRule));

        GrayTagFilter filter = new GrayTagFilter(properties);

        // 未命中规则且外部伪造 X-Gray-Tag 时，必须剥离
        MockServerWebExchange spoofed = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders/list")
                        .header(ChaosHeaders.GRAY_TAG, "canary-spoof")
                        .build());
        AtomicReference<String> spoofedDownstream = new AtomicReference<>();
        StepVerifier.create(filter.filter(spoofed, next -> {
            spoofedDownstream.set(next.getRequest().getHeaders().getFirst(ChaosHeaders.GRAY_TAG));
            return Mono.empty();
        })).verifyComplete();
        assertThat(spoofedDownstream.get()).isNull();

        // 命中租户 + 用户 + 路径 + 请求头规则时，注入规则计算的 X-Gray-Tag
        MockServerWebExchange matched = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders/list")
                        .header(ChaosHeaders.GRAY_TAG, "canary-spoof")
                        .header("X-Channel", "beta")
                        .build());
        matched.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_TENANT_ID, "tenant-vip");
        matched.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_USER_ID, "1001");
        AtomicReference<String> matchedDownstream = new AtomicReference<>();
        StepVerifier.create(filter.filter(matched, next -> {
            matchedDownstream.set(next.getRequest().getHeaders().getFirst(ChaosHeaders.GRAY_TAG));
            assertThat(GatewayExchangeAttributes.grayTag(next)).isEqualTo("canary-v2");
            return Mono.empty();
        })).verifyComplete();
        assertThat(matchedDownstream.get()).isEqualTo("canary-v2");
    }

    @Test
    void shouldAllowSanitizedExternalGrayHeaderOnlyWhenExplicitlyEnabled() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.setGrayEnabled(true);
        properties.getGray().setAllowExternalGrayTag(true);
        GrayTagFilter filter = new GrayTagFilter(properties);

        MockServerWebExchange validExternal = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(ChaosHeaders.GRAY_TAG, "gray-blue")
                        .build());
        AtomicReference<String> forwarded = new AtomicReference<>();
        StepVerifier.create(filter.filter(validExternal, next -> {
            forwarded.set(next.getRequest().getHeaders().getFirst(ChaosHeaders.GRAY_TAG));
            return Mono.empty();
        })).verifyComplete();
        assertThat(forwarded.get()).isEqualTo("gray-blue");

        // 含有非法控制字符或空格的灰度标签仍被净化剔除
        MockServerWebExchange invalidExternal = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(ChaosHeaders.GRAY_TAG, "bad tag\r\ninjected")
                        .build());
        AtomicReference<String> sanitized = new AtomicReference<>();
        StepVerifier.create(filter.filter(invalidExternal, next -> {
            sanitized.set(next.getRequest().getHeaders().getFirst(ChaosHeaders.GRAY_TAG));
            return Mono.empty();
        })).verifyComplete();
        assertThat(sanitized.get()).isNull();
    }
}
