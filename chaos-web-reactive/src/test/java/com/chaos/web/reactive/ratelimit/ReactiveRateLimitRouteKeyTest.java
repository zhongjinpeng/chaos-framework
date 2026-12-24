package com.chaos.web.reactive.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import org.springframework.context.support.StaticApplicationContext;
import reactor.core.publisher.Mono;

/**
 * 响应式限流按路由计数测试：换路径变量不能绕过限流。
 */
class ReactiveRateLimitRouteKeyTest {

    @Test
    void pathVariablesShareOneBucket() {
        ChaosWebReactiveProperties properties = new ChaosWebReactiveProperties();
        properties.getRateLimit().setDefaultPermitsPerSecond(1);
        ReactiveRateLimitWebFilter filter = new ReactiveRateLimitWebFilter(
                properties, new InMemoryReactiveRateLimiter(100), null, null,
                exchange -> Mono.just("OrderController#get"));

        MockServerWebExchange first = MockServerWebExchange.from(MockServerHttpRequest.get("/orders/1").build());
        filter.filter(first, ex -> Mono.empty()).block();
        MockServerWebExchange second = MockServerWebExchange.from(MockServerHttpRequest.get("/orders/2").build());
        filter.filter(second, ex -> Mono.empty()).block();

        assertThat(first.getResponse().getStatusCode()).isNull();
        assertThat(second.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void unresolvedRoutesFallBackToSingleBucket() {
        ChaosWebReactiveProperties properties = new ChaosWebReactiveProperties();
        List<String> keys = new ArrayList<>();
        ReactiveRateLimitWebFilter filter = new ReactiveRateLimitWebFilter(
                properties, (key, permits) -> {
                    keys.add(key);
                    return Mono.just(true);
                }, null, null, exchange -> Mono.empty());

        filter.filter(MockServerWebExchange.from(MockServerHttpRequest.get("/random/a").build()),
                ex -> Mono.empty()).block();
        filter.filter(MockServerWebExchange.from(MockServerHttpRequest.get("/random/b").build()),
                ex -> Mono.empty()).block();

        assertThat(keys).hasSize(2).allSatisfy(key -> assertThat(key).endsWith(":*"));
        assertThat(keys.get(0)).isEqualTo(keys.get(1));
    }

    @Test
    void handlerMethodResolverUsesMethodSignature() throws Exception {
        StaticApplicationContext context = new StaticApplicationContext();
        context.registerSingleton("orderController", OrderController.class);
        context.refresh();
        RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
        mapping.setApplicationContext(context);
        mapping.afterPropertiesSet();
        HandlerMethodRateLimitRouteResolver resolver = new HandlerMethodRateLimitRouteResolver(() -> List.of(mapping));

        String route = resolver.resolve(
                MockServerWebExchange.from(MockServerHttpRequest.get("/orders/42").build())).block();
        String missing = resolver.resolve(
                MockServerWebExchange.from(MockServerHttpRequest.get("/nothing").build())).block();

        String randomId = resolver.resolve(
                MockServerWebExchange.from(MockServerHttpRequest.get("/nothing/123/x/y").build())).block();

        assertThat(route).isEqualTo(OrderController.class.getName() + "#get");
        // 未命中时按路径模板计数：ID 段归一，超过 3 段截断
        assertThat(missing).isEqualTo("path:GET /nothing");
        assertThat(randomId).isEqualTo("path:GET /nothing/{id}/x/**");
    }

    @Test
    void functionalRoutesUseMatchingPatternAndRestoreAttributes() throws Exception {
        org.springframework.web.reactive.function.server.RouterFunction<?> routes =
                org.springframework.web.reactive.function.server.RouterFunctions.route(
                        org.springframework.web.reactive.function.server.RequestPredicates.GET("/items/{id}"),
                        request -> org.springframework.web.reactive.function.server.ServerResponse.ok().build());
        org.springframework.web.reactive.function.server.support.RouterFunctionMapping routerMapping =
                new org.springframework.web.reactive.function.server.support.RouterFunctionMapping(routes);
        HandlerMethodRateLimitRouteResolver resolver =
                new HandlerMethodRateLimitRouteResolver(List::of, () -> List.of(routerMapping));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/items/7").build());

        assertThat(resolver.resolve(exchange).block()).isEqualTo("fn:GET /items/{id}");
        assertThat(exchange.getAttributes())
                .doesNotContainKey(org.springframework.web.reactive.function.server.RouterFunctions
                        .MATCHING_PATTERN_ATTRIBUTE);
    }

    /**
     * 控制器方法上的 @RateLimit 决定阈值与窗口：每分钟 2 次，第 3 次 429；未标注的方法仍按全局默认值。
     */
    @Test
    void annotatedHandlerUsesItsOwnPermitsAndWindow() throws Exception {
        HandlerMethodRateLimitRouteResolver resolver = orderResolver();
        List<String> calls = new ArrayList<>();
        InMemoryReactiveRateLimiter delegate = new InMemoryReactiveRateLimiter(100);
        ReactiveRateLimiter recording = new ReactiveRateLimiter() {
            @Override
            public Mono<Boolean> tryAcquire(String key, int permitsPerSecond) {
                calls.add(permitsPerSecond + "/PT1S");
                return delegate.tryAcquire(key, permitsPerSecond);
            }

            @Override
            public Mono<Boolean> tryAcquire(String key, int permits, java.time.Duration window) {
                calls.add(permits + "/" + window);
                return delegate.tryAcquire(key, permits, window);
            }
        };
        ReactiveRateLimitWebFilter filter = new ReactiveRateLimitWebFilter(
                new ChaosWebReactiveProperties(), recording, null, null, resolver);

        assertThat(status(filter, "/orders/sms")).isNull();
        assertThat(status(filter, "/orders/sms")).isNull();
        assertThat(status(filter, "/orders/sms")).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(status(filter, "/orders/42")).isNull();

        assertThat(calls).containsExactly("2/PT1M", "2/PT1M", "2/PT1M", "100/PT1S");
    }

    /**
     * 限流存储不可用时全局默认拒绝；onError = ALLOW 的接口单独放行，REJECT 的接口在全局放行时仍拒绝。
     */
    @Test
    void limiterFailureRejectsByDefaultAndHonorsPerEndpointPolicy() throws Exception {
        HandlerMethodRateLimitRouteResolver resolver = orderResolver();
        ReactiveRateLimiter failing = (key, permits) -> Mono.error(new IllegalStateException("redis down"));

        ReactiveRateLimitWebFilter closed = new ReactiveRateLimitWebFilter(
                new ChaosWebReactiveProperties(), failing, null, null, resolver);
        assertThat(status(closed, "/orders/42")).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(status(closed, "/orders/readonly")).isNull();

        ChaosWebReactiveProperties openProperties = new ChaosWebReactiveProperties();
        openProperties.getRateLimit().setFailOpen(true);
        ReactiveRateLimitWebFilter open = new ReactiveRateLimitWebFilter(
                openProperties, failing, null, null, resolver);
        assertThat(status(open, "/orders/42")).isNull();
        assertThat(status(open, "/orders/login")).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    private static org.springframework.http.HttpStatusCode status(ReactiveRateLimitWebFilter filter, String path) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
        filter.filter(exchange, ex -> Mono.empty()).block();
        return exchange.getResponse().getStatusCode();
    }

    private static HandlerMethodRateLimitRouteResolver orderResolver() throws Exception {
        StaticApplicationContext context = new StaticApplicationContext();
        context.registerSingleton("orderController", OrderController.class);
        context.refresh();
        RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
        mapping.setApplicationContext(context);
        mapping.afterPropertiesSet();
        return new HandlerMethodRateLimitRouteResolver(() -> List.of(mapping));
    }

    @Controller
    static class OrderController {

        @GetMapping("/orders/{id}")
        Map<String, String> get(@PathVariable String id) {
            return Map.of("id", id);
        }

        @RateLimit(permits = 2, window = "1m")
        @GetMapping("/orders/sms")
        Map<String, String> sms() {
            return Map.of();
        }

        @RateLimit(onError = com.chaos.core.ratelimit.RateLimitFailurePolicy.ALLOW)
        @GetMapping("/orders/readonly")
        Map<String, String> readonly() {
            return Map.of();
        }

        @RateLimit(onError = com.chaos.core.ratelimit.RateLimitFailurePolicy.REJECT)
        @GetMapping("/orders/login")
        Map<String, String> login() {
            return Map.of();
        }
    }
}
