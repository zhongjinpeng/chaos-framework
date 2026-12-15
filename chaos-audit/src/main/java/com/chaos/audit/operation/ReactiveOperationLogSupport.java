package com.chaos.audit.operation;

import com.chaos.audit.operation.OperationLogInterceptor.CallContext;
import com.chaos.audit.operation.OperationLogInterceptor.Completion;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import java.util.concurrent.CancellationException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

/**
 * Reactor 返回值的操作日志支持，只在 classpath 存在 Reactor 时加载。
 *
 * @author Michael
 * @since 1.0.0
 */
final class ReactiveOperationLogSupport {

    private ReactiveOperationLogSupport() {
    }

    static boolean isReactive(Object result) {
        return result instanceof Mono<?> || result instanceof Flux<?>;
    }

    static Object observe(Object result, Completion completion) {
        if (result instanceof Mono<?> mono) {
            return Mono.deferContextual(context -> {
                Completion current = completion.restart();
                CallContext call = callContext(context);
                return mono
                        .doOnSuccess(value -> current.finish(value, null, call))
                        .doOnError(error -> current.finish(null, error, call))
                        .doOnCancel(() -> current.finish(null, new CancellationException(), call));
            });
        }
        return Flux.deferContextual(context -> {
            Completion current = completion.restart();
            CallContext call = callContext(context);
            return ((Flux<?>) result)
                    .doOnComplete(() -> current.finish(null, null, call))
                    .doOnError(error -> current.finish(null, error, call))
                    .doOnCancel(() -> current.finish(null, new CancellationException(), call));
        });
    }

    private static CallContext callContext(ContextView context) {
        RequestContextSnapshot snapshot = context.getOrDefault(
                RequestContextSnapshot.class, RequestContext.current().orElse(null));
        return CallContext.of(snapshot);
    }
}
