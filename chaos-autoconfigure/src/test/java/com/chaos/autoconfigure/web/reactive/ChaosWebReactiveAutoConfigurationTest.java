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
import com.chaos.web.reactive.xss.ReactiveXssMode;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration;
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
                    ChaosWebReactiveAutoConfiguration.class))
            // 2.0.0 起 chaos.security.enabled 默认开启，未配置 JWK 的用例显式关闭资源服务器鉴权
            .withPropertyValues("chaos.security.enabled=false");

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
                    assertThat(context).hasBean("chaosReactiveMdcContextPropagation");
                    assertThat(context.getBean(ReactiveSecurityWebFilter.class))
                            .extracting("mode").isEqualTo(ReactiveXssMode.REJECT);
                    assertThat(context.getBean(ReactiveRateLimiter.class))
                            .isInstanceOf(InMemoryReactiveRateLimiter.class);
                    assertThat(context.getBean(ReactiveIdempotentRepository.class))
                            .isInstanceOf(InMemoryReactiveIdempotentRepository.class);
                });

        contextRunner
                .withPropertyValues("chaos.web.request-timing-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ReactiveAccessLogWebFilter.class));
    }

    @Test
    void shouldDisableFailOnNullForPrimitivesByDefaultAndRespectExplicitOverride() {
        record SamplePayload(boolean flag) {
        }
        contextRunner.run(context -> {
            var builder = tools.jackson.databind.json.JsonMapper.builder();
            context.getBean("chaosReactiveJacksonPrimitiveNullCustomizer",
                    org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer.class).customize(builder);
            assertThat(builder.build().readValue("{}", SamplePayload.class).flag()).isFalse();
        });
        contextRunner.withPropertyValues("chaos.web.fail-on-null-for-primitives=true").run(context -> {
            var builder = tools.jackson.databind.json.JsonMapper.builder();
            context.getBean("chaosReactiveJacksonPrimitiveNullCustomizer",
                    org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer.class).customize(builder);
            assertThat(builder.build().deserializationConfig()
                    .isEnabled(tools.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)).isTrue();
        });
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
                        "chaos.security.enabled=true",
                        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:9000/oauth2/jwks")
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

    @Test
    void shouldWireJacksonOpenApiAndMessageSourceIntoReactiveStack() {
        org.springframework.context.support.StaticMessageSource customMessageSource =
                new org.springframework.context.support.StaticMessageSource();
        customMessageSource.addMessage("order.locked", java.util.Locale.SIMPLIFIED_CHINESE, "订单已锁定");

        contextRunner
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration.class))
                .withBean(org.springframework.context.MessageSource.class, () -> customMessageSource)
                .withPropertyValues(
                        "chaos.openapi.oauth2.enabled=true",
                        "chaos.openapi.oauth2.scopes[read]=读取",
                        "chaos.openapi.oauth2.schemes[webOAuth2].token-url=/oauth2/token")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(com.chaos.autoconfigure.support.ProductionSafetyEnforcer.class);
                    assertThat(context).hasBean("chaosReactiveJacksonCustomizer");
                    assertThat(context).hasSingleBean(
                            com.chaos.web.reactive.openapi.ReactiveResultOperationCustomizer.class);
                    assertThat(context).hasSingleBean(org.springdoc.core.customizers.PropertyCustomizer.class);
                    assertThat(context).hasBean("chaosOAuth2OpenApiCustomizer");

                    io.swagger.v3.oas.models.OpenAPI openApi = new io.swagger.v3.oas.models.OpenAPI();
                    context.getBean("chaosOAuth2OpenApiCustomizer",
                            org.springdoc.core.customizers.OpenApiCustomizer.class).customise(openApi);
                    assertThat(openApi.getComponents().getSecuritySchemes()).containsKey("webOAuth2");

                    tools.jackson.databind.ObjectMapper mapper =
                            context.getBean(tools.jackson.databind.ObjectMapper.class);
                    String serialized = mapper.writeValueAsString(java.util.Map.of("bigId", 9_007_199_254_740_993L));
                    assertThat(serialized).contains("\"9007199254740993\"");

                    ReactiveGlobalExceptionHandler handler = context.getBean(ReactiveGlobalExceptionHandler.class);
                    org.springframework.mock.web.server.MockServerWebExchange zhEx =
                            org.springframework.mock.web.server.MockServerWebExchange.from(
                                    org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/orders")
                                            .header("Accept-Language", "zh-CN")
                                            .build());
                    var response = handler.handleChaosException(
                            new com.chaos.core.exception.BizException(
                                    com.chaos.core.exception.CommonErrorCode.BAD_REQUEST, "order.locked"),
                            zhEx).block();
                    assertThat(response.getBody().message()).isEqualTo("订单已锁定");
                });
    }

    @Test
    void shouldFailFastWithChaosDiagnosticWhenReactiveSecurityConfigurationIsIncomplete() {
        // 1. JWT 模式缺少 jwk-set-uri 且无自定义 ReactiveJwtDecoder
        contextRunner
                .withPropertyValues("chaos.security.enabled=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("spring.security.oauth2.resourceserver.jwt.jwk-set-uri"));

        // 2. 提供自定义 ReactiveJwtDecoder 时非生产环境允许启动
        contextRunner
                .withBean(org.springframework.security.oauth2.jwt.ReactiveJwtDecoder.class,
                        () -> token -> Mono.error(new UnsupportedOperationException()))
                .withPropertyValues("chaos.security.enabled=true")
                .run(context -> assertThat(context).hasNotFailed());

        // 3. 生产模式下 JWT 缺少 issuer-uri 或 audiences 阻断启动
        contextRunner
                .withBean(ReactiveStringRedisTemplate.class, () -> mock(ReactiveStringRedisTemplate.class))
                .withBean(com.chaos.security.api.token.JwtRevocationService.class,
                        () -> mock(com.chaos.security.api.token.JwtRevocationService.class))
                .withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.security.enabled=true",
                        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=https://auth.example.com/oauth2/jwks")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("issuer-uri")
                        .hasMessageContaining("audiences"));

        // 4. OPAQUE 模式缺少 introspection-uri / client-id / client-secret 阻断启动
        contextRunner
                .withPropertyValues(
                        "chaos.security.enabled=true",
                        "chaos.security.token.type=OPAQUE")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("introspection-uri"));

        contextRunner
                .withPropertyValues(
                        "chaos.security.enabled=true",
                        "chaos.security.token.type=OPAQUE",
                        "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri=http://localhost:9000/oauth2/introspect")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("client-id"));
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
