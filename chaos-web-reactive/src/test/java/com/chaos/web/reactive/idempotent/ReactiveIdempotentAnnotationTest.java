package com.chaos.web.reactive.idempotent;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import com.chaos.web.reactive.ratelimit.HandlerMethodRateLimitRouteResolver;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import reactor.core.publisher.Mono;

/**
 * WebFlux {@code @Idempotent} 注解运行时生效测试：强制幂等不能依赖客户端自觉带请求头。
 */
class ReactiveIdempotentAnnotationTest {

    private ReactiveIdempotentWebFilter filter;

    private final AtomicInteger executions = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        StaticApplicationContext context = new StaticApplicationContext();
        context.registerSingleton("payController", PayController.class);
        context.refresh();
        RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
        mapping.setApplicationContext(context);
        mapping.afterPropertiesSet();
        filter = new ReactiveIdempotentWebFilter(
                new ChaosWebReactiveProperties(), new InMemoryReactiveIdempotentRepository(100), null);
        filter.setHandlerMethodResolver(
                new HandlerMethodRateLimitRouteResolver(() -> List.of(mapping))::resolveHandlerMethod);
    }

    /**
     * requireKey = true（默认）的接口缺少请求头时被拒绝，业务不执行。
     */
    @Test
    void missingHeaderIsRejectedWhenKeyIsRequired() {
        assertThat(call(MockServerHttpRequest.post("/pay").build())).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(executions).hasValue(0);
    }

    /**
     * requireKey = false 的接口缺少请求头时放行；未标注的接口保持“带头才校验”的原有约定。
     */
    @Test
    void missingHeaderPassesWhenKeyIsOptionalOrHandlerIsNotAnnotated() {
        assertThat(call(MockServerHttpRequest.post("/optional").build())).isNull();
        assertThat(call(MockServerHttpRequest.post("/plain").build())).isNull();
        assertThat(executions).hasValue(2);
    }

    /**
     * 带请求头时重复提交返回 409，业务只执行一次。
     */
    @Test
    void duplicateSubmissionIsRejected() {
        assertThat(call(MockServerHttpRequest.post("/pay").header("Idempotency-Key", "k-1").build())).isNull();
        assertThat(call(MockServerHttpRequest.post("/pay").header("Idempotency-Key", "k-1").build()))
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(executions).hasValue(1);
    }

    /**
     * 固定 key 不需要请求头，并且对配置的 HTTP 方法之外的接口（GET）同样生效。
     */
    @Test
    void fixedKeyAppliesWithoutHeaderEvenForMethodsOutsideTheConfiguredList() {
        assertThat(call(MockServerHttpRequest.get("/settle").build())).isNull();
        assertThat(call(MockServerHttpRequest.get("/settle").build())).isEqualTo(HttpStatus.CONFLICT);
        assertThat(executions).hasValue(1);
    }

    private HttpStatusCode call(MockServerHttpRequest request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, ex -> {
            executions.incrementAndGet();
            return Mono.empty();
        }).block();
        return exchange.getResponse().getStatusCode();
    }

    @Controller
    static class PayController {

        @Idempotent
        @PostMapping("/pay")
        Map<String, String> pay() {
            return Map.of();
        }

        @Idempotent(requireKey = false)
        @PostMapping("/optional")
        Map<String, String> optional() {
            return Map.of();
        }

        @PostMapping("/plain")
        Map<String, String> plain() {
            return Map.of();
        }

        @Idempotent(key = "daily-settle")
        @GetMapping("/settle")
        Map<String, String> settle() {
            return Map.of();
        }
    }
}
