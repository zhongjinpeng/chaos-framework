package com.chaos.autoconfigure.web.reactive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.web.reactive.client.ReactiveResilienceExchangeFilterFunction;
import com.chaos.web.reactive.client.ReactiveTraceExchangeFilterFunction;
import com.chaos.web.reactive.exception.ReactiveGlobalExceptionHandler;
import com.chaos.web.reactive.filter.ReactiveAccessLogWebFilter;
import com.chaos.web.reactive.filter.ReactiveTraceWebFilter;
import com.chaos.web.reactive.idempotent.IdempotentRepositoryReactiveAdapter;
import com.chaos.web.reactive.idempotent.InMemoryReactiveIdempotentRepository;
import com.chaos.web.reactive.idempotent.ReactiveIdempotentRepository;
import com.chaos.web.reactive.idempotent.ReactiveIdempotentWebFilter;
import com.chaos.web.reactive.idempotent.RedisReactiveIdempotentRepository;
import com.chaos.web.reactive.ratelimit.InMemoryReactiveRateLimiter;
import com.chaos.web.reactive.ratelimit.RateLimiterReactiveAdapter;
import com.chaos.web.reactive.ratelimit.ReactiveRateLimitWebFilter;
import com.chaos.web.reactive.ratelimit.ReactiveRateLimiter;
import com.chaos.web.reactive.ratelimit.RedisReactiveRateLimiter;
import com.chaos.web.reactive.result.ReactiveResultHandler;
import com.chaos.web.reactive.security.ReactiveBearerAuthenticationWebFilter;
import com.chaos.web.reactive.xss.ReactiveSecurityWebFilter;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.reactive.WebFluxAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * {@link ChaosWebReactiveAutoConfiguration} 自动装配单元测试。
 */
class ChaosWebReactiveAutoConfigurationTest {

    private final ReactiveWebApplicationContextRunner contextRunner = new ReactiveWebApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader(org.springframework.cloud.gateway.filter.GlobalFilter.class))
            .withConfiguration(AutoConfigurations.of(
                    WebFluxAutoConfiguration.class,
                    ChaosWebReactiveAutoConfiguration.class));

    @Test
    void shouldRegisterAllReactiveWebComponentsWhenNotGateway() {
        contextRunner
                .withPropertyValues("spring.application.name=reactive-order")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ReactiveGlobalExceptionHandler.class);
                    assertThat(context).hasSingleBean(ReactiveResultHandler.class);
                    assertThat(context).hasSingleBean(ReactiveTraceWebFilter.class);
                    assertThat(context).hasSingleBean(ReactiveAccessLogWebFilter.class);
                    assertThat(context).hasSingleBean(ReactiveSecurityWebFilter.class);
                    assertThat(context).hasSingleBean(ReactiveRateLimitWebFilter.class);
                    assertThat(context).hasSingleBean(ReactiveIdempotentWebFilter.class);
                    assertThat(context).hasSingleBean(ReactiveTraceExchangeFilterFunction.class);
                    assertThat(context).hasSingleBean(ReactiveResilienceExchangeFilterFunction.class);
                    assertThat(context).hasBean("loadBalancedWebClientBuilder");
                    assertThat(context.getBean(ReactiveRateLimiter.class))
                            .isInstanceOf(InMemoryReactiveRateLimiter.class);
                    assertThat(context.getBean(ReactiveIdempotentRepository.class))
                            .isInstanceOf(InMemoryReactiveIdempotentRepository.class);
                });

        contextRunner
                .withPropertyValues("chaos.web.reactive.request-timing-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ReactiveAccessLogWebFilter.class));
    }

    @Test
    void shouldPreferRedisReactiveStoresAndEnforceProductionSafety() {
        contextRunner
                .withBean(ReactiveStringRedisTemplate.class, () -> mock(ReactiveStringRedisTemplate.class))
                .withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ReactiveRateLimiter.class))
                            .isInstanceOf(RedisReactiveRateLimiter.class);
                    assertThat(context.getBean(ReactiveIdempotentRepository.class))
                            .isInstanceOf(RedisReactiveIdempotentRepository.class);
                });

        contextRunner
                .withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .isInstanceOf(ChaosDiagnosticException.class);
                });
    }

    @Test
    void shouldAdaptCoreRedissonRateLimiterAndIdempotentRepositoryInProductionMode() {
        RateLimiter distributedRateLimiter = ctx -> true;
        IdempotentRepository distributedIdempotent = new IdempotentRepository() {
            @Override
            public boolean saveIfAbsent(String key, Duration ttl) {
                return true;
            }
        };

        contextRunner
                .withBean(RateLimiter.class, () -> distributedRateLimiter)
                .withBean(IdempotentRepository.class, () -> distributedIdempotent)
                .withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ReactiveRateLimiter.class))
                            .isInstanceOf(RateLimiterReactiveAdapter.class);
                    assertThat(context.getBean(ReactiveIdempotentRepository.class))
                            .isInstanceOf(IdempotentRepositoryReactiveAdapter.class);
                });
    }

    @Test
    void shouldWireReactiveBearerAuthenticationAndCustomizeLoadBalancedWebClientBuilder() {
        contextRunner
                .withUserConfiguration(CustomLoadBalancedWebClientConfig.class)
                .withPropertyValues(
                        "chaos.web.reactive.security.enabled=true",
                        "chaos.web.reactive.security.jwt.jwk-set-uri=http://localhost:9000/oauth2/jwks")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ReactiveBearerAuthenticationWebFilter.class);

                    WebClient.Builder lbBuilder = context.getBean("customLbBuilder", WebClient.Builder.class);
                    AtomicReference<ClientRequest> captured = new AtomicReference<>();
                    WebClient client = lbBuilder
                            .exchangeFunction(req -> {
                                captured.set(req);
                                return Mono.just(ClientResponse.create(HttpStatus.OK).build());
                            })
                            .build();
                    client.get().uri("http://order-service/ping")
                            .exchangeToMono(resp -> Mono.just(resp.statusCode()))
                            .contextWrite(ctx -> ctx.put(
                                    RequestContextSnapshot.class,
                                    new RequestContextSnapshot(
                                            "4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7",
                                            "t-1", "u-1", "app", "gray-v1")))
                            .block();

                    assertThat(captured.get().headers().getFirst(ChaosHeaders.TRACE_ID))
                            .isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
                    assertThat(captured.get().headers().getFirst(ChaosHeaders.TENANT_ID)).isEqualTo("t-1");
                    assertThat(captured.get().headers().getFirst(ChaosHeaders.USER_ID)).isEqualTo("u-1");
                    assertThat(captured.get().headers().getFirst(ChaosHeaders.GRAY_TAG)).isEqualTo("gray-v1");
                });
    }

    @Test
    void shouldBackOffInsideGatewayClasspath() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        WebFluxAutoConfiguration.class,
                        ChaosWebReactiveAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ReactiveGlobalExceptionHandler.class);
                    assertThat(context).doesNotHaveBean(ReactiveTraceWebFilter.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomLoadBalancedWebClientConfig {

        @Bean
        @LoadBalanced
        WebClient.Builder customLbBuilder() {
            return WebClient.builder();
        }
    }
}
