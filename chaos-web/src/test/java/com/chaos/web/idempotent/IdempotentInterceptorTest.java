package com.chaos.web.idempotent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chaos.core.context.RequestContext;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.web.advice.ResultResponseBodyAdvice;
import com.chaos.web.config.ChaosWebProperties;
import com.chaos.web.exception.GlobalExceptionHandler;
import com.chaos.web.support.TestController;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 幂等拦截器测试。
 *
 * <p>必须经过 MockMvc 完整链路：业务异常被 GlobalExceptionHandler 处理后 afterCompletion 的 ex 为 null，
 * 只有这样才能复现"失败后 key 不释放"的问题。</p>
 */
class IdempotentInterceptorTest {

    private MockMvc mockMvc;

    private TestController controller;

    private InMemoryIdempotentRepository repository;

    @BeforeEach
    void setUp() {
        controller = new TestController();
        repository = new InMemoryIdempotentRepository();
        IdempotentInterceptor interceptor = new IdempotentInterceptor(
                repository, new DefaultIdempotentKeyGenerator(), new ChaosWebProperties());
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(interceptor)
                .build();
    }

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    /**
     * 成功请求保留占位，重复提交返回 409。
     */
    @Test
    void shouldRejectDuplicateAfterSuccess() throws Exception {
        mockMvc.perform(post("/orders").header("Idempotency-Key", "k1")).andExpect(status().isOk());
        mockMvc.perform(post("/orders").header("Idempotency-Key", "k1")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COMMON_IDEMPOTENT_REJECTED"));

        assertThat(controller.created).hasValue(1);
    }

    /**
     * 业务失败（已被全局异常处理器转换为 400）后必须释放占位，允许客户端重试。
     */
    @Test
    void shouldReleaseKeyWhenHandledExceptionProducesErrorResponse() throws Exception {
        mockMvc.perform(post("/orders").param("fail", "true").header("Idempotency-Key", "k2"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/orders").header("Idempotency-Key", "k2")).andExpect(status().isOk());
        assertThat(repository.size()).isEqualTo(1);
    }

    /**
     * 缺少幂等 key 时默认拒绝，而不是用 traceId 兜底假装受保护。
     */
    @Test
    void shouldRejectMissingKeyByDefault() throws Exception {
        mockMvc.perform(post("/orders"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_BAD_REQUEST"));
        assertThat(controller.created).hasValue(0);
    }

    /**
     * 带了格式非法的幂等 key（超长或含空白）时返回 400，即使接口不强制要求 key；与 WebFlux 行为一致。
     */
    @Test
    void shouldRejectMalformedKeyEvenWhenKeyOptional() throws Exception {
        mockMvc.perform(post("/orders/optional-key").header("Idempotency-Key", "k".repeat(129)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_BAD_REQUEST"));
        mockMvc.perform(post("/orders/optional-key").header("Idempotency-Key", "has space"))
                .andExpect(status().isBadRequest());
        assertThat(controller.created).hasValue(0);

        mockMvc.perform(post("/orders/optional-key").header("Idempotency-Key", "  ")).andExpect(status().isOk());
        assertThat(controller.created).hasValue(1);
    }

    /**
     * requireKey=false 时缺少 key 直接放行。
     */
    @Test
    void shouldSkipWhenKeyOptional() throws Exception {
        mockMvc.perform(post("/orders/optional-key")).andExpect(status().isOk());
        mockMvc.perform(post("/orders/optional-key")).andExpect(status().isOk());
        assertThat(controller.created).hasValue(2);
    }

    /**
     * 不同用户使用相同 Idempotency-Key 不应互相阻塞。
     */
    @Test
    void shouldIsolateKeysByUser() throws Exception {
        RequestContext.setUserId("user-a");
        mockMvc.perform(post("/orders").header("Idempotency-Key", "same")).andExpect(status().isOk());
        RequestContext.setUserId("user-b");
        mockMvc.perform(post("/orders").header("Idempotency-Key", "same")).andExpect(status().isOk());

        assertThat(controller.created).hasValue(2);
    }

    /**
     * 开启载荷指纹后，同一个 key 换了请求内容必须返回 422 而不是再执行一次；相同内容仍按重复请求返回 409。
     */
    @Test
    void shouldRejectSameKeyWithDifferentPayloadWith422WhenFingerprintEnabled() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().setIncludePayloadDigest(true);
        MockMvc fingerprinted = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(new IdempotentInterceptor(
                        repository, new DefaultIdempotentKeyGenerator(), properties))
                .build();

        fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-1"))
                .andExpect(status().isOk());
        fingerprinted.perform(post("/orders").param("sku", "B").header("Idempotency-Key", "fp-1"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("COMMON_IDEMPOTENT_PAYLOAD_MISMATCH"));
        fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COMMON_IDEMPOTENT_REJECTED"));

        assertThat(controller.created).hasValue(1);
    }

    /**
     * 首次请求失败时同时清理指纹，客户端修正请求内容后可以用同一个 key 重试。
     */
    @Test
    void shouldAllowRetryWithCorrectedPayloadAfterFailureWhenFingerprintEnabled() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().setIncludePayloadDigest(true);
        MockMvc fingerprinted = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(new IdempotentInterceptor(
                        repository, new DefaultIdempotentKeyGenerator(), properties))
                .build();

        fingerprinted.perform(post("/orders").param("fail", "true").header("Idempotency-Key", "fp-2"))
                .andExpect(status().isBadRequest());
        fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-2"))
                .andExpect(status().isOk());

        assertThat(controller.created).hasValue(1);
    }

    /**
     * 写指纹标记失败（例如 Redis 抖动）时必须释放占位，同一个 key 重试不能在 TTL 内一直返回 409。
     */
    @Test
    void shouldReleaseLockWhenFingerprintMarkerWriteFails() throws Exception {
        InMemoryIdempotentRepository flaky = new InMemoryIdempotentRepository() {
            private final AtomicBoolean first = new AtomicBoolean(true);

            @Override
            public void save(String key, java.time.Duration ttl) {
                if (key.contains(IdempotentInterceptor.FINGERPRINT_SEGMENT) && first.compareAndSet(true, false)) {
                    throw new IllegalStateException("redis unavailable");
                }
                super.save(key, ttl);
            }
        };
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().setIncludePayloadDigest(true);
        MockMvc fingerprinted = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(new IdempotentInterceptor(flaky, new DefaultIdempotentKeyGenerator(), properties))
                .build();

        fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-flaky"))
                .andExpect(status().is5xxServerError());
        fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-flaky"))
                .andExpect(status().isOk());

        assertThat(controller.created).hasValue(1);
    }

    /**
     * 回归：并发重复请求恰好落在"首个请求已占位、指纹尚未写入"的窗口内时，必须返回 409 而不是 422。
     *
     * <p>仓储在写入指纹标记前暂停首个请求，确定性地复现该窗口。</p>
     */
    @Test
    void concurrentDuplicateBetweenLockAndFingerprintWriteShouldGet409() throws Exception {
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        InMemoryIdempotentRepository pausing = new InMemoryIdempotentRepository() {
            private final AtomicBoolean first = new AtomicBoolean(true);

            @Override
            public void save(String key, java.time.Duration ttl) {
                if (key.contains(IdempotentInterceptor.FINGERPRINT_SEGMENT) && first.compareAndSet(true, false)) {
                    paused.countDown();
                    try {
                        resume.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                super.save(key, ttl);
            }
        };
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().setIncludePayloadDigest(true);
        MockMvc fingerprinted = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(new IdempotentInterceptor(
                        pausing, new DefaultIdempotentKeyGenerator(), properties))
                .build();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> firstStatus = executor.submit(() -> fingerprinted
                    .perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-race"))
                    .andReturn().getResponse().getStatus());
            assertThat(paused.await(5, TimeUnit.SECONDS)).isTrue();

            fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-race"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("COMMON_IDEMPOTENT_REJECTED"));
            fingerprinted.perform(post("/orders").param("sku", "B").header("Idempotency-Key", "fp-race"))
                    .andExpect(status().isUnprocessableContent());

            resume.countDown();
            assertThat(firstStatus.get(5, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
        assertThat(controller.created).hasValue(1);
    }

    /**
     * 未覆盖带指纹占位方法的自定义仓储回退到指纹标记校验，载荷不一致仍返回 422。
     */
    @Test
    void customRepositoryWithoutAtomicFingerprintFallsBackToMarkerCheck() throws Exception {
        InMemoryIdempotentRepository backing = new InMemoryIdempotentRepository();
        com.chaos.core.idempotent.IdempotentRepository legacy = new com.chaos.core.idempotent.IdempotentRepository() {
            @Override
            public boolean saveIfAbsent(String key, java.time.Duration ttl) {
                return backing.saveIfAbsent(key, ttl);
            }

            @Override
            public void save(String key, java.time.Duration ttl) {
                backing.save(key, ttl);
            }

            @Override
            public boolean exists(String key) {
                return backing.exists(key);
            }

            @Override
            public void remove(String key) {
                backing.remove(key);
            }
        };
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().setIncludePayloadDigest(true);
        MockMvc fingerprinted = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(new IdempotentInterceptor(legacy, new DefaultIdempotentKeyGenerator(), properties))
                .build();

        fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-legacy"))
                .andExpect(status().isOk());
        fingerprinted.perform(post("/orders").param("sku", "B").header("Idempotency-Key", "fp-legacy"))
                .andExpect(status().isUnprocessableContent());
        fingerprinted.perform(post("/orders").param("sku", "A").header("Idempotency-Key", "fp-legacy"))
                .andExpect(status().isConflict());
    }

    /**
     * 开启载荷指纹时，没有覆盖原子占位方法的自定义仓储启动即 WARN；内置仓储不告警。
     */
    @Test
    void shouldWarnWhenCustomRepositoryLacksAtomicFingerprintAcquire() {
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(IdempotentInterceptor.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ChaosWebProperties properties = new ChaosWebProperties();
            properties.getIdempotent().setIncludePayloadDigest(true);
            com.chaos.core.idempotent.IdempotentRepository custom = (key, ttl) -> true;
            new IdempotentInterceptor(custom, new DefaultIdempotentKeyGenerator(), properties);
            new IdempotentInterceptor(repository, new DefaultIdempotentKeyGenerator(), properties);

            assertThat(appender.list).singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage()).contains("acquire(key, ttl, fingerprint)"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    /**
     * 载荷指纹覆盖完整请求体：只在 64 KiB 之后不同的两份 JSON 也返回 422；超过摘要上限的请求体返回 413。
     */
    @Test
    void fingerprintCoversWholeBodyAndRejectsOversizedBody() throws Exception {
        ChaosWebProperties properties = new ChaosWebProperties();
        properties.getIdempotent().setIncludePayloadDigest(true);
        properties.getIdempotent().setMaxPayloadDigestSize(org.springframework.util.unit.DataSize.ofKilobytes(256));
        MockMvc fingerprinted = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultResponseBodyAdvice())
                .addInterceptors(new IdempotentInterceptor(
                        repository, new DefaultIdempotentKeyGenerator(), properties))
                .addFilters(new IdempotentPayloadCachingFilter(properties))
                .build();
        String padding = "x".repeat(100 * 1024);

        fingerprinted.perform(post("/orders/json").contentType("application/json")
                        .content("{\"pad\":\"" + padding + "\",\"item\":\"A\"}")
                        .header("Idempotency-Key", "fp-big"))
                .andExpect(status().isOk());
        fingerprinted.perform(post("/orders/json").contentType("application/json")
                        .content("{\"pad\":\"" + padding + "\",\"item\":\"B\"}")
                        .header("Idempotency-Key", "fp-big"))
                .andExpect(status().isUnprocessableContent());
        fingerprinted.perform(post("/orders/json").contentType("application/json")
                        .content("{\"pad\":\"" + "x".repeat(300 * 1024) + "\"}")
                        .header("Idempotency-Key", "fp-huge"))
                .andExpect(status().isContentTooLarge());

        assertThat(controller.created).hasValue(1);
    }
}
