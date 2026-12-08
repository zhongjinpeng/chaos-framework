package com.chaos.audit.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import com.chaos.core.context.RequestContextSnapshot;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 异步与响应式返回值的操作日志测试：必须以最终结果为准。
 */
class AsyncOperationLogTest {

    private final List<AuditEvent> events = new CopyOnWriteArrayList<>();

    private final AsyncService service = proxy();

    @Test
    void shouldRecordMonoOnlyAfterCompletionWithReactorContext() {
        Mono<String> pending = service.mono(false);
        assertThat(events).isEmpty();

        pending.contextWrite(context -> context.put(RequestContextSnapshot.class,
                new RequestContextSnapshot("t1", "s1", "tenant-a", "u1", "app"))).block();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).outcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(events.get(0).tenantId()).isEqualTo("tenant-a");
        assertThat(events.get(0).principalId()).isEqualTo("u1");
        assertThat(events.get(0).attributes().values()).contains("结果 done");
    }

    @Test
    void shouldRecordReactiveFailureAndCancellation() {
        assertThatThrownBy(() -> service.mono(true).block()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.flux().blockLast()).isInstanceOf(IllegalStateException.class);
        service.never().subscribe().dispose();
        assertThat(events).hasSize(3).allMatch(event -> event.outcome() == AuditOutcome.FAILURE);
    }

    @Test
    void shouldRecordFutureByFinalResult() {
        CompletableFuture<String> future = new CompletableFuture<>();
        service.future(future);
        assertThat(events).isEmpty();
        future.completeExceptionally(new IllegalStateException("boom"));
        assertThat(events).hasSize(1);
        assertThat(events.get(0).outcome()).isEqualTo(AuditOutcome.FAILURE);
    }

    private AsyncService proxy() {
        ProxyFactory factory = new ProxyFactory(new AsyncService());
        factory.setProxyTargetClass(true);
        factory.addAdvisor(new OperationLogAdvisor(new OperationLogInterceptor(events::add, Object::toString)));
        return (AsyncService) factory.getProxy();
    }

    static class AsyncService {

        @OperationLog(module = "m", action = "mono", description = "结果 #{#result}")
        public Mono<String> mono(boolean fail) {
            return fail ? Mono.error(new IllegalStateException("boom")) : Mono.just("done");
        }

        @OperationLog(module = "m", action = "flux")
        public Flux<String> flux() {
            return Flux.just("a").concatWith(Flux.error(new IllegalStateException("boom")));
        }

        @OperationLog(module = "m", action = "never")
        public Mono<String> never() {
            return Mono.never();
        }

        @OperationLog(module = "m", action = "future")
        public CompletableFuture<String> future(CompletableFuture<String> future) {
            return future;
        }
    }
}
