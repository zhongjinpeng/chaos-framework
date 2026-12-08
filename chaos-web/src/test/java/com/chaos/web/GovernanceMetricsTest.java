package com.chaos.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.RecordingChaosMetrics;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.web.advice.ResultResponseBodyAdvice;
import com.chaos.web.config.ChaosWebProperties;
import com.chaos.web.exception.GlobalExceptionHandler;
import com.chaos.web.idempotent.DefaultIdempotentKeyGenerator;
import com.chaos.web.idempotent.IdempotentInterceptor;
import com.chaos.web.idempotent.IdempotentResponseReplayFilter;
import com.chaos.web.ratelimit.DefaultRateLimitKeyResolver;
import com.chaos.web.ratelimit.RateLimitInterceptor;
import com.chaos.web.ratelimit.RateLimitKeyResolver;
import com.chaos.web.support.ClientIpResolver;
import com.chaos.web.support.TestController;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;

/**
 * 治理埋点测试。
 */
class GovernanceMetricsTest {

    private final RecordingChaosMetrics metrics = new RecordingChaosMetrics();

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    private MockMvc mockMvc(ChaosWebProperties properties, InMemoryIdempotentRecordStore recordStore) {
        return mockMvc(
                properties,
                recordStore,
                new InMemoryRateLimiter(),
                new DefaultRateLimitKeyResolver(new ClientIpResolver(List.of())));
    }

    private MockMvc mockMvc(
            ChaosWebProperties properties,
            InMemoryIdempotentRecordStore recordStore,
            RateLimiter rateLimiter,
            RateLimitKeyResolver keyResolver) {
        InMemoryIdempotentRepository repository = new InMemoryIdempotentRepository();
        return MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(
                        new RateLimitInterceptor(properties, rateLimiter, keyResolver, metrics),
                        new IdempotentInterceptor(repository, new DefaultIdempotentKeyGenerator(),
                                properties, recordStore, null, metrics))
                .addFilters(new IdempotentResponseReplayFilter(recordStore, properties, metrics))
                .build();
    }

    /**
     * 限流拒绝要计入指标并带 source 与 dimension 标签（ip / user / tenant / custom）。
     */
    @Test
    void shouldCountRateLimitRejectionsWithDimensions() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getRateLimit().setDefaultPermitsPerSecond(1);
        MockMvc mockMvc = mockMvc(properties, new InMemoryIdempotentRecordStore());

        mockMvc.perform(get("/limited")).andExpect(status().isOk());
        mockMvc.perform(get("/limited")).andExpect(status().isTooManyRequests());

        RequestContext.setUserId("u-100");
        mockMvc.perform(get("/limited")).andExpect(status().isOk());
        mockMvc.perform(get("/limited")).andExpect(status().isTooManyRequests());
        RequestContext.clear();

        RequestContext.setTenantId("t-200");
        mockMvc.perform(get("/limited-tenant")).andExpect(status().isOk());
        mockMvc.perform(get("/limited-tenant")).andExpect(status().isTooManyRequests());
        RequestContext.clear();

        assertThat(metrics.recorded()).containsExactly(
                ChaosMeterNames.RATE_LIMIT_REJECTED + "{" + ChaosMeterNames.TAG_SOURCE + ",web,"
                        + ChaosMeterNames.TAG_DIMENSION + ",ip}",
                ChaosMeterNames.RATE_LIMIT_REJECTED + "{" + ChaosMeterNames.TAG_SOURCE + ",web,"
                        + ChaosMeterNames.TAG_DIMENSION + ",user}",
                ChaosMeterNames.RATE_LIMIT_REJECTED + "{" + ChaosMeterNames.TAG_SOURCE + ",web,"
                        + ChaosMeterNames.TAG_DIMENSION + ",tenant}");
    }

    /**
     * 自定义限流解析器维度为 custom，且底层限流存储故障时按 failOpen 记录错误埋点。
     */
    @Test
    void shouldRecordCustomDimensionAndRateLimitErrorsOnBackendFailure() throws Exception {
        ChaosWebProperties openProps = new ChaosWebProperties();
        openProps.getRateLimit().setFailOpen(true);
        MockMvc openMvc = mockMvc(
                openProps,
                new InMemoryIdempotentRecordStore(),
                ctx -> {
                    throw new IllegalStateException("redis timeout");
                },
                (req, hm) -> "biz-key");

        openMvc.perform(get("/limited")).andExpect(status().isOk());

        ChaosWebProperties closedProps = new ChaosWebProperties();
        closedProps.getRateLimit().setFailOpen(false);
        MockMvc closedMvc = mockMvc(
                closedProps,
                new InMemoryIdempotentRecordStore(),
                ctx -> {
                    throw new IllegalStateException("redis timeout");
                },
                (req, hm) -> "biz-key");

        closedMvc.perform(get("/limited")).andExpect(status().isTooManyRequests());

        assertThat(metrics.recorded()).containsExactly(
                ChaosMeterNames.RATE_LIMIT_ERRORS + "{source,web,outcome,fail-open}",
                ChaosMeterNames.RATE_LIMIT_ERRORS + "{source,web,outcome,fail-closed}",
                ChaosMeterNames.RATE_LIMIT_REJECTED + "{source,web,dimension,custom}");
    }

    @Test
    void shouldCountIdempotentRejection() throws Exception {
        MockMvc mockMvc = mockMvc(new ChaosWebProperties(), new InMemoryIdempotentRecordStore());

        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k1")).andExpect(status().isOk());
        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k1")).andExpect(status().isConflict());

        assertThat(metrics.recorded()).containsExactly(
                ChaosMeterNames.IDEMPOTENT_REJECTED + "{" + ChaosMeterNames.TAG_SOURCE + ",web}");
    }

    @Test
    void shouldCountIdempotentReplay() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().getReplay().setEnabled(true);
        MockMvc mockMvc = mockMvc(properties, new InMemoryIdempotentRecordStore());

        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k2")).andExpect(status().isOk());
        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k2")).andExpect(status().isOk());

        assertThat(metrics.recorded()).containsExactly(
                ChaosMeterNames.IDEMPOTENT_REPLAYED + "{" + ChaosMeterNames.TAG_SOURCE + ",web}");
    }

    @Test
    void shouldCountSkippedRecordWhenBodyTooLargeOrStreaming() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().getReplay().setEnabled(true);
        properties.getIdempotent().getReplay().setMaxBodySize(DataSize.ofBytes(1));
        MockMvc mockMvc = mockMvc(properties, new InMemoryIdempotentRecordStore());

        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k3")).andExpect(status().isOk());
        mockMvc.perform(post("/orders/export-stream").header(ChaosHeaders.IDEMPOTENCY_KEY, "k4"))
                .andExpect(status().isOk());

        assertThat(metrics.recorded()).containsExactly(
                ChaosMeterNames.IDEMPOTENT_RECORD_SKIPPED + "{" + ChaosMeterNames.TAG_REASON + ",too-large}",
                ChaosMeterNames.IDEMPOTENT_RECORD_SKIPPED + "{" + ChaosMeterNames.TAG_REASON + ",streaming}");
    }

    @Test
    void shouldNotRecordAnythingForAllowedRequests() throws Exception {
        MockMvc mockMvc = mockMvc(new ChaosWebProperties(), new InMemoryIdempotentRecordStore());

        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "ok")).andExpect(status().isOk());

        assertThat(metrics.recorded()).isEmpty();
    }
}
