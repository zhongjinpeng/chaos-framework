package com.chaos.trace.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContext;
import com.chaos.trace.TraceContext;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/**
 * {@link TraceContextTaskDecorator} 跨线程上下文捕获、恢复与清理测试。
 */
class TraceContextTaskDecoratorTest {

    @AfterEach
    void tearDown() {
        TraceContext.clear();
        RequestContext.clear();
    }

    @Test
    void shouldPropagateTraceRequestAndMdcAcrossWorkerThreadAndRestoreCleanly() throws Exception {
        TraceContextTaskDecorator decorator = new TraceContextTaskDecorator();
        TraceContext.start("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7", "tenant-x", "user-y", "trace-app");

        AtomicReference<String> workerTraceId = new AtomicReference<>();
        AtomicReference<String> workerTenantId = new AtomicReference<>();
        AtomicReference<String> workerMdcTrace = new AtomicReference<>();
        AtomicReference<String> afterCloseTraceId = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);

        Runnable decorated = decorator.decorate(() -> {
            workerTraceId.set(TraceContext.traceId());
            workerTenantId.set(RequestContext.tenantId());
            workerMdcTrace.set(MDC.get("traceId"));
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.execute(() -> {
                decorated.run();
                afterCloseTraceId.set(TraceContext.traceId());
                latch.countDown();
            });
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(workerTraceId.get()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(workerTenantId.get()).isEqualTo("tenant-x");
        assertThat(workerMdcTrace.get()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(afterCloseTraceId.get()).isEmpty();
    }
}
