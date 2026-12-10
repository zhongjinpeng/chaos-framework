package com.chaos.web.idempotent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.trace.TraceContext;
import com.chaos.web.advice.ResultResponseBodyAdvice;
import com.chaos.web.config.ChaosWebProperties;
import com.chaos.web.exception.GlobalExceptionHandler;
import com.chaos.web.support.TestController;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;

/**
 * 幂等响应回放测试（同步、异步 CompletableFuture/DeferredResult、有界流式缓冲、多值响应头、TraceId 同步与载荷摘要）。
 */
class IdempotentResponseReplayTest {

    private MockMvc mockMvc;

    private TestController controller;

    private InMemoryIdempotentRepository repository;

    private InMemoryIdempotentRecordStore recordStore;

    private ChaosWebProperties properties;

    @BeforeEach
    void setUp() {
        controller = new TestController();
        repository = new InMemoryIdempotentRepository();
        recordStore = new InMemoryIdempotentRecordStore();
        properties = new ChaosWebProperties();
        properties.getIdempotent().getReplay().setEnabled(true);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(new IdempotentInterceptor(
                        repository, new DefaultIdempotentKeyGenerator(), properties, recordStore, null))
                .addFilters(new IdempotentResponseReplayFilter(recordStore, properties))
                .build();
    }

    @AfterEach
    void tearDown() {
        TraceContext.clear();
        RequestContext.clear();
    }

    @Test
    void shouldReplayFirstResponseOnDuplicateAndSyncCurrentTraceIdHeader() throws Exception {
        TraceContext.start("11111111111111111111111111111111", null, "", "", "order-svc");
        String first = mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k1"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(ChaosHeaders.IDEMPOTENCY_REPLAYED))
                .andReturn().getResponse().getContentAsString();

        TraceContext.start("22222222222222222222222222222222", null, "", "", "order-svc");
        String replayed = mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k1"))
                .andExpect(status().isOk())
                .andExpect(header().string(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true"))
                .andExpect(header().string(ChaosHeaders.TRACE_ID, "22222222222222222222222222222222"))
                .andReturn().getResponse().getContentAsString();

        assertThat(replayed).contains("\"id\":1");
        assertThat(first).contains("\"id\":1");
        assertThat(controller.created).hasValue(1);
    }

    @Test
    void shouldCaptureAndReplayAsyncCompletableFutureAndDeferredResultResponses() throws Exception {
        MvcResult futureStart = mockMvc.perform(post("/orders/async-future")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "async-f1"))
                .andExpect(request().asyncStarted())
                .andReturn();
        String futureFirst = mockMvc.perform(asyncDispatch(futureStart))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String futureReplayed = mockMvc.perform(post("/orders/async-future")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "async-f1"))
                .andExpect(status().isOk())
                .andExpect(header().string(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true"))
                .andReturn().getResponse().getContentAsString();
        assertThat(futureReplayed).isEqualTo(futureFirst).contains("\"mode\":\"future\"");

        MvcResult deferredStart = mockMvc.perform(post("/orders/async-deferred")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "async-d1"))
                .andExpect(request().asyncStarted())
                .andReturn();
        String deferredFirst = mockMvc.perform(asyncDispatch(deferredStart))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String deferredReplayed = mockMvc.perform(post("/orders/async-deferred")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "async-d1"))
                .andExpect(status().isOk())
                .andExpect(header().string(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true"))
                .andReturn().getResponse().getContentAsString();
        assertThat(deferredReplayed).isEqualTo(deferredFirst).contains("\"mode\":\"deferred\"");
        assertThat(controller.created).hasValue(2);
    }

    @Test
    void shouldPreserveMultiValueHeadersOnReplay() throws Exception {
        properties.getIdempotent().getReplay().setStoredHeaders(List.of("Location", "X-Multi-Tag"));

        mockMvc.perform(post("/orders/multi-headers").header(ChaosHeaders.IDEMPOTENCY_KEY, "mh-1"))
                .andExpect(status().isCreated())
                .andExpect(header().stringValues("X-Multi-Tag", "alpha", "beta"));

        mockMvc.perform(post("/orders/multi-headers").header(ChaosHeaders.IDEMPOTENCY_KEY, "mh-1"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/orders/1"))
                .andExpect(header().stringValues("X-Multi-Tag", "alpha", "beta"))
                .andExpect(header().string(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true"));
    }

    @Test
    void shouldBypassHeapBufferingForStreamingExportsAndDeliverDirectStream() throws Exception {
        String exported = mockMvc.perform(post("/orders/export-stream")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "stream-1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(exported).isEqualTo("xlsx-binary-payload-bytes");
        assertThat(recordStore.size()).isZero();

        mockMvc.perform(post("/orders/export-stream").header(ChaosHeaders.IDEMPOTENCY_KEY, "stream-1"))
                .andExpect(status().isConflict());
    }

    @Test
    void shouldRejectSameKeyWithDifferentPayloadWhenFingerprintEnabled() throws Exception {
        properties.getIdempotent().setIncludePayloadDigest(true);

        mockMvc.perform(post("/orders/json")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "same-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"item\":\"SKU-A\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.item").value("SKU-A"));

        // 相同 Idempotency-Key + 相同载荷：命中回放
        mockMvc.perform(post("/orders/json")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "same-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"item\":\"SKU-A\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true"))
                .andExpect(jsonPath("$.data.item").value("SKU-A"));

        // 相同 Idempotency-Key + 不同载荷：按 IETF Idempotency-Key 草案返回 422，既不执行也不回放另一份载荷的响应
        mockMvc.perform(post("/orders/json")
                        .header(ChaosHeaders.IDEMPOTENCY_KEY, "same-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"item\":\"SKU-B\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(header().doesNotExist(ChaosHeaders.IDEMPOTENCY_REPLAYED))
                .andExpect(jsonPath("$.code").value("COMMON_IDEMPOTENT_PAYLOAD_MISMATCH"));

        assertThat(controller.created).hasValue(1);
    }

    @Test
    void shouldReplayStatusAndLocationHeader() throws Exception {
        mockMvc.perform(post("/orders/created").header(ChaosHeaders.IDEMPOTENCY_KEY, "k2"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/orders/1"));

        mockMvc.perform(post("/orders/created").header(ChaosHeaders.IDEMPOTENCY_KEY, "k2"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/orders/1"))
                .andExpect(header().string(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true"))
                .andExpect(jsonPath("$.data.id").value(1));

        assertThat(controller.created).hasValue(1);
    }

    @Test
    void shouldNotReplayFailedResponse() throws Exception {
        mockMvc.perform(post("/orders").param("fail", "true").header(ChaosHeaders.IDEMPOTENCY_KEY, "k3"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k3"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(ChaosHeaders.IDEMPOTENCY_REPLAYED));

        assertThat(controller.created).hasValue(1);
    }

    @Test
    void shouldRejectWhileFirstRequestIsStillInFlight() throws Exception {
        String inFlightKey = new DefaultIdempotentKeyGenerator().generate(
                new IdempotentKeyContext("", "k4", "POST", "/orders", "", "", ""));
        repository.saveIfAbsent(inFlightKey, properties.getIdempotent().getTtl());

        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k4"))
                .andExpect(status().isConflict());

        assertThat(controller.created).hasValue(0);
    }

    @Test
    void shouldKeepRejectingWhenAnnotationDisablesReplay() throws Exception {
        mockMvc.perform(post("/orders/no-replay").header(ChaosHeaders.IDEMPOTENCY_KEY, "k5"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/orders/no-replay").header(ChaosHeaders.IDEMPOTENCY_KEY, "k5"))
                .andExpect(status().isConflict());

        assertThat(recordStore.size()).isZero();
    }

    @Test
    void shouldSkipRecordWhenBodyExceedsLimit() throws Exception {
        properties.getIdempotent().getReplay().setMaxBodySize(DataSize.ofBytes(1));

        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k6"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "k6"))
                .andExpect(status().isConflict());

        assertThat(recordStore.size()).isZero();
    }

    @Test
    void shouldIsolateReplayByUser() throws Exception {
        RequestContext.setUserId("user-a");
        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "same")).andExpect(status().isOk());
        RequestContext.setUserId("user-b");
        mockMvc.perform(post("/orders").header(ChaosHeaders.IDEMPOTENCY_KEY, "same"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(ChaosHeaders.IDEMPOTENCY_REPLAYED));

        assertThat(controller.created).hasValue(2);
    }
}
