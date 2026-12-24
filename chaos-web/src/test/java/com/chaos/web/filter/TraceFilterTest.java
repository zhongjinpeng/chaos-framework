package com.chaos.web.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.trace.TraceContext;
import com.chaos.trace.log.MdcKeys;
import com.chaos.web.support.ClientIpResolver;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Servlet trace 过滤器测试。
 */
class TraceFilterTest {

    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    private static final String UPSTREAM_SPAN_ID = "00f067aa0ba902b7";

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    /**
     * 不可信对端传入的 tracestate / baggage 被丢弃，不会转发给下游；traceparent 照常沿用。
     */
    @Test
    void shouldDropTraceStateAndBaggageFromUntrustedPeers() throws Exception {
        TraceFilter filter = new TraceFilter("order-service");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader(ChaosHeaders.TRACEPARENT, TRACEPARENT);
        request.addHeader(ChaosHeaders.TRACESTATE, "vendor=state");
        request.addHeader(ChaosHeaders.BAGGAGE, "role=admin");
        FilterChain chain = (servletRequest, servletResponse) -> {
            assertThat(TraceContext.traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
            assertThat(TraceContext.traceState()).isEmpty();
            assertThat(TraceContext.baggage()).isEmpty();
        };

        filter.doFilter(request, new MockHttpServletResponse(), chain);
    }

    @Test
    void shouldReadAndWriteW3cTraceHeaders() throws Exception {
        TraceFilter filter = new TraceFilter("order-service");
        filter.setTrustBaggageHeaders(true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader(ChaosHeaders.TRACEPARENT, TRACEPARENT);
        request.addHeader(ChaosHeaders.SPAN_ID, UPSTREAM_SPAN_ID);
        request.addHeader(ChaosHeaders.TRACESTATE, "vendor=state");
        request.addHeader(ChaosHeaders.BAGGAGE, "tenant=acme");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (servletRequest, servletResponse) -> {
            assertThat(TraceContext.traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
            assertThat(TraceContext.spanId()).hasSize(16).isNotEqualTo(UPSTREAM_SPAN_ID);
            assertThat(TraceContext.traceState()).isEqualTo("vendor=state");
            assertThat(TraceContext.baggage()).isEqualTo("tenant=acme");
        };

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(ChaosHeaders.TRACE_ID)).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(response.getHeader(ChaosHeaders.SPAN_ID)).hasSize(16);
        assertThat(response.getHeader(ChaosHeaders.SPAN_ID)).isNotEqualTo(UPSTREAM_SPAN_ID);
        assertThat(response.getHeader(ChaosHeaders.TRACEPARENT))
                .startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-");
        assertThat(response.getHeader(ChaosHeaders.TRACESTATE)).isEqualTo("vendor=state");
    }

    @Test
    void shouldIgnoreIdentityHeadersByDefault() throws Exception {
        TraceFilter filter = new TraceFilter("order-service");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader(ChaosHeaders.USER_ID, "1");
        request.addHeader(ChaosHeaders.TENANT_ID, "tenant-b");
        request.addHeader(ChaosHeaders.GRAY_TAG, "canary-v2");
        AtomicReference<String> userId = new AtomicReference<>();
        AtomicReference<String> tenantId = new AtomicReference<>();
        AtomicReference<String> grayTag = new AtomicReference<>();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            userId.set(RequestContext.userId());
            tenantId.set(RequestContext.tenantId());
            grayTag.set(RequestContext.grayTag());
        });

        assertThat(userId).hasValue("");
        assertThat(tenantId).hasValue("");
        assertThat(grayTag).hasValue("");
    }

    @Test
    void shouldPropagateAndCleanGrayTagFromTrustedProxyOrExplicitSwitch() throws Exception {
        TraceFilter proxyFilter = new TraceFilter(
                "order-service", new ClientIpResolver(List.of("10.0.0.0/8")), false, false, CurrentSpanProvider.NONE);
        MockHttpServletRequest proxyReq = new MockHttpServletRequest("GET", "/api/orders");
        proxyReq.setRemoteAddr("10.1.2.3");
        proxyReq.addHeader(ChaosHeaders.GRAY_TAG, "canary-2026");

        AtomicReference<String> observedContextGray = new AtomicReference<>();
        AtomicReference<String> observedMdcGray = new AtomicReference<>();
        AtomicReference<Object> observedAttrGray = new AtomicReference<>();

        proxyFilter.doFilter(proxyReq, new MockHttpServletResponse(), (req, res) -> {
            observedContextGray.set(RequestContext.grayTag());
            observedMdcGray.set(MDC.get(MdcKeys.GRAY_TAG));
            observedAttrGray.set(req.getAttribute(RequestContextAttributes.GRAY_TAG));
        });

        assertThat(observedContextGray).hasValue("canary-2026");
        assertThat(observedMdcGray).hasValue("canary-2026");
        assertThat(observedAttrGray).hasValue("canary-2026");
        assertThat(RequestContext.grayTag()).isEmpty();
        assertThat(MDC.get(MdcKeys.GRAY_TAG)).isNull();

        TraceFilter explicitGrayFilter = new TraceFilter(
                "order-service", new ClientIpResolver(), false, true, CurrentSpanProvider.NONE);
        MockHttpServletRequest directReq = new MockHttpServletRequest("GET", "/api/orders");
        directReq.setRemoteAddr("203.0.113.5");
        directReq.addHeader(ChaosHeaders.GRAY_TAG, "blue");
        explicitGrayFilter.doFilter(directReq, new MockHttpServletResponse(),
                (req, res) -> observedContextGray.set(RequestContext.grayTag()));
        assertThat(observedContextGray).hasValue("blue");

        MockHttpServletRequest maliciousReq = new MockHttpServletRequest("GET", "/api/orders");
        maliciousReq.addHeader(ChaosHeaders.GRAY_TAG, "bad\nheader");
        explicitGrayFilter.doFilter(maliciousReq, new MockHttpServletResponse(),
                (req, res) -> observedContextGray.set(RequestContext.grayTag()));
        assertThat(observedContextGray).hasValue("");
    }

    @Test
    void shouldTrustIdentityHeadersOnlyFromTrustedProxy() throws Exception {
        TraceFilter filter = new TraceFilter(
                "order-service", new ClientIpResolver(List.of("10.0.0.0/8")), true, CurrentSpanProvider.NONE);
        AtomicReference<String> userId = new AtomicReference<>();

        MockHttpServletRequest trusted = new MockHttpServletRequest("GET", "/api/orders");
        trusted.setRemoteAddr("10.1.1.1");
        trusted.addHeader(ChaosHeaders.USER_ID, "1001");
        filter.doFilter(trusted, new MockHttpServletResponse(), (req, res) -> userId.set(RequestContext.userId()));
        assertThat(userId).hasValue("1001");

        MockHttpServletRequest untrusted = new MockHttpServletRequest("GET", "/api/orders");
        untrusted.setRemoteAddr("203.0.113.9");
        untrusted.addHeader(ChaosHeaders.USER_ID, "1001");
        filter.doFilter(untrusted, new MockHttpServletResponse(), (req, res) -> userId.set(RequestContext.userId()));
        assertThat(userId).hasValue("");
    }

    @Test
    void shouldRejectMaliciousTenantEvenFromTrustedProxy() throws Exception {
        TraceFilter filter = new TraceFilter(
                "order-service", new ClientIpResolver(List.of("127.0.0.1")), true, CurrentSpanProvider.NONE);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader(ChaosHeaders.TENANT_ID, "x' OR '1'='1");
        AtomicReference<String> tenantId = new AtomicReference<>();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> tenantId.set(RequestContext.tenantId()));

        assertThat(tenantId).hasValue("");
    }

    @Test
    void shouldClearAllRegisteredContextsAfterRequest() throws Exception {
        ContextPropagation.register(new LeakyAccessor());
        TraceFilter filter = new TraceFilter("order-service");

        filter.doFilter(new MockHttpServletRequest("GET", "/api"), new MockHttpServletResponse(),
                (req, res) -> LEAKY.set("tenant-from-business-code"));

        assertThat(LEAKY.get()).isNull();
        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    void shouldAdoptExternalSpanWhenAvailable() throws Exception {
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String spanId = "a1b2c3d4e5f60718";
        TraceFilter filter = new TraceFilter("svc", new ClientIpResolver(), false,
                () -> Optional.of(new CurrentSpanProvider.SpanIds(traceId, spanId)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api");
        request.addHeader(ChaosHeaders.TRACEPARENT, TRACEPARENT);

        filter.doFilter(request, response, (req, res) -> {
            assertThat(TraceContext.traceId()).isEqualTo(traceId);
            assertThat(TraceContext.spanId()).isEqualTo(spanId);
        });

        assertThat(response.getHeader(ChaosHeaders.TRACEPARENT)).isEqualTo("00-" + traceId + "-" + spanId + "-01");
    }

    @Test
    void shouldRegenerateIllegalLegacyTraceId() throws Exception {
        TraceFilter filter = new TraceFilter("svc");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api");
        request.addHeader(ChaosHeaders.TRACE_ID, "<script>alert(1)</script>");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertThat(response.getHeader(ChaosHeaders.TRACE_ID)).matches("[0-9a-f]{32}");
    }

    private static final ThreadLocal<String> LEAKY = new ThreadLocal<>();

    private static final class LeakyAccessor implements ContextAccessor<String> {

        @Override
        public String capture() {
            return LEAKY.get();
        }

        @Override
        public Scope restore(String snapshot) {
            String previous = LEAKY.get();
            if (snapshot == null) {
                LEAKY.remove();
            } else {
                LEAKY.set(snapshot);
            }
            return () -> {
                if (previous == null) {
                    LEAKY.remove();
                } else {
                    LEAKY.set(previous);
                }
            };
        }
    }

    @Test
    void shouldRestoreContextOnAsyncDispatch() throws Exception {
        TraceFilter filter = new TraceFilter("order-service");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader(ChaosHeaders.TRACEPARENT, TRACEPARENT);
        request.setAsyncSupported(true);
        filter.doFilter(request, new MockHttpServletResponse(), (servletRequest, servletResponse) -> {
            // 认证阶段写入的身份请求属性
            servletRequest.setAttribute(RequestContextAttributes.USER_ID, "u-1");
            servletRequest.setAttribute(RequestContextAttributes.TENANT_ID, "t-1");
        });
        assertThat(TraceContext.traceId()).isEmpty();

        request.setDispatcherType(DispatcherType.ASYNC);
        AtomicReference<String> traceId = new AtomicReference<>();
        AtomicReference<String> tenantId = new AtomicReference<>();
        AtomicReference<String> userId = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (servletRequest, servletResponse) -> {
            traceId.set(TraceContext.traceId());
            tenantId.set(RequestContext.tenantId());
            userId.set(RequestContext.userId());
        });

        assertThat(traceId.get()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(tenantId.get()).isEqualTo("t-1");
        assertThat(userId.get()).isEqualTo("u-1");
        assertThat(TraceContext.traceId()).isEmpty();
        assertThat(RequestContext.current()).isEmpty();
    }
}
