package com.chaos.trace.feign;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.trace.TraceContext;
import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TraceFeignRequestInterceptorTest {

    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    /**
     * 服务间调用必须透传 W3C traceparent，断在这里整条链路就拼不起来了。
     */
    @Test
    void shouldPropagateW3cHeaders() {
        TraceContext.start("", "", TRACEPARENT, "vendor=state", "tenant=acme", "", "", "order-service");
        RequestTemplate template = new RequestTemplate();

        new TraceFeignRequestInterceptor().apply(template);

        assertThat(template.headers().get(ChaosHeaders.TRACE_ID))
                .containsExactly("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(template.headers().get(ChaosHeaders.SPAN_ID).iterator().next()).hasSize(16);
        assertThat(template.headers().get(ChaosHeaders.TRACEPARENT).iterator().next())
                .startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-")
                .endsWith("-01");
        assertThat(template.headers().get(ChaosHeaders.TRACESTATE)).containsExactly("vendor=state");
        assertThat(template.headers().get(ChaosHeaders.BAGGAGE)).containsExactly("tenant=acme");
    }

    /**
     * 身份请求头只发给内网服务：服务发现目标和登记的内部主机带，指向外部地址的客户端不带。
     */
    @Test
    void identityHeadersGoOnlyToInternalTargets() {
        TraceContext.start("", "", TRACEPARENT, "", "", "tenant-a", "1001", "order-service");
        TraceFeignRequestInterceptor interceptor =
                new TraceFeignRequestInterceptor(java.util.List.of(".svc.cluster.local", "billing.internal"));

        RequestTemplate discovery = template("user-service", "http://user-service");
        interceptor.apply(discovery);
        assertThat(discovery.headers().get(ChaosHeaders.USER_ID)).containsExactly("1001");
        assertThat(discovery.headers().get(ChaosHeaders.TENANT_ID)).containsExactly("tenant-a");

        RequestTemplate suffix = template("pay", "http://pay.prod.svc.cluster.local:8080/api");
        interceptor.apply(suffix);
        assertThat(suffix.headers()).containsKey(ChaosHeaders.USER_ID);

        RequestTemplate external = template("partner", "https://api.partner.example.com");
        interceptor.apply(external);
        assertThat(external.headers()).doesNotContainKeys(ChaosHeaders.USER_ID, ChaosHeaders.TENANT_ID);
        assertThat(external.headers()).containsKey(ChaosHeaders.TRACE_ID);

        // 主机名只是以登记的主机结尾（不是点分后缀）时不算内部主机。
        RequestTemplate lookalike = template("x", "https://evilbilling.internal.example.com");
        interceptor.apply(lookalike);
        assertThat(lookalike.headers()).doesNotContainKey(ChaosHeaders.USER_ID);

        RequestTemplate noTarget = new RequestTemplate();
        interceptor.apply(noTarget);
        assertThat(noTarget.headers()).doesNotContainKey(ChaosHeaders.USER_ID);
    }

    private static RequestTemplate template(String name, String url) {
        RequestTemplate template = new RequestTemplate();
        template.feignTarget(new feign.Target.HardCodedTarget<>(Object.class, name, url));
        return template;
    }
}
