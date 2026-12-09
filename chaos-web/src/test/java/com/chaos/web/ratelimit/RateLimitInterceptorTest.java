package com.chaos.web.ratelimit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chaos.core.context.RequestContext;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.web.config.ChaosWebProperties;
import com.chaos.web.exception.GlobalExceptionHandler;
import com.chaos.web.support.ClientIpResolver;
import com.chaos.web.support.TestController;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 限流拦截器测试。
 */
class RateLimitInterceptorTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        RateLimitInterceptor interceptor = new RateLimitInterceptor(
                new ChaosWebProperties(),
                new InMemoryRateLimiter(),
                new DefaultRateLimitKeyResolver(new ClientIpResolver(List.of("10.0.0.0/8"))));
        mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(interceptor)
                .build();
    }

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void shouldRejectWhenPermitsExhausted() throws Exception {
        mockMvc.perform(get("/limited")).andExpect(status().isOk());
        mockMvc.perform(get("/limited")).andExpect(status().isTooManyRequests());
    }

    /**
     * 回归：异步接口在 ASYNC 再派发时会再次进入 preHandle，曾被重复计数：限额减半，
     * 且业务已执行成功后仍可能返回 429。
     */
    @Test
    void shouldCountAsyncEndpointOncePerRequest() throws Exception {
        var result = mockMvc.perform(get("/limited-async"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted())
                .andReturn();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(result))
                .andExpect(status().isOk());

        mockMvc.perform(get("/limited-async")).andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldNotBypassLimitWithForgedForwardedFor() throws Exception {
        mockMvc.perform(get("/limited").header("X-Forwarded-For", "1.1.1.1")).andExpect(status().isOk());
        mockMvc.perform(get("/limited").header("X-Forwarded-For", "2.2.2.2")).andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldLimitPerRealClientBehindTrustedProxy() throws Exception {
        mockMvc.perform(get("/limited").with(request -> {
            request.setRemoteAddr("10.0.0.2");
            return request;
        }).header("X-Forwarded-For", "198.51.100.1")).andExpect(status().isOk());
        mockMvc.perform(get("/limited").with(request -> {
            request.setRemoteAddr("10.0.0.2");
            return request;
        }).header("X-Forwarded-For", "198.51.100.2")).andExpect(status().isOk());
    }

    @Test
    void shouldNotLimitUnannotatedEndpointsByDefault() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getRateLimit().setDefaultPermitsPerSecond(1);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(
                properties, new InMemoryRateLimiter(), new DefaultRateLimitKeyResolver(new ClientIpResolver()));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(interceptor)
                .build();

        mvc.perform(get("/map")).andExpect(status().isOk());
        mvc.perform(get("/map")).andExpect(status().isOk());
    }

    @Test
    void shouldLimitUnannotatedEndpointsWhenGlobalModeEnabled() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getRateLimit().setMode(ChaosWebProperties.RateLimitMode.GLOBAL);
        properties.getRateLimit().setDefaultPermitsPerSecond(1);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(
                properties, new InMemoryRateLimiter(), new DefaultRateLimitKeyResolver(new ClientIpResolver()));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(interceptor)
                .build();

        mvc.perform(get("/map")).andExpect(status().isOk());
        mvc.perform(get("/map")).andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldSupportFailOpenAndFailClosedWhenRateLimiterThrows() throws Exception {
        ChaosWebProperties openProps = new ChaosWebProperties();
        openProps.getRateLimit().setFailOpen(true);
        MockMvc openMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new RateLimitInterceptor(
                        openProps,
                        ctx -> {
                            throw new IllegalStateException("redis unreachable");
                        },
                        new DefaultRateLimitKeyResolver()))
                .build();
        openMvc.perform(get("/limited")).andExpect(status().isOk());

        ChaosWebProperties closedProps = new ChaosWebProperties();
        closedProps.getRateLimit().setFailOpen(false);
        MockMvc closedMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new RateLimitInterceptor(
                        closedProps,
                        ctx -> {
                            throw new IllegalStateException("redis unreachable");
                        },
                        new DefaultRateLimitKeyResolver()))
                .build();
        closedMvc.perform(get("/limited")).andExpect(status().isTooManyRequests());
    }
}
