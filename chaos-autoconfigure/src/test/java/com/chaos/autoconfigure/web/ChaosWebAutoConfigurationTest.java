package com.chaos.autoconfigure.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.core.dict.DictEnum;
import com.chaos.core.dict.EnumDictionaryProvider;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.push.InMemoryPushTicketStore;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushRelay;
import com.chaos.core.push.PushTicketStore;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.security.config.ChaosSecurityProperties;
import com.chaos.web.config.ChaosWebProperties;
import com.chaos.web.dict.DictJacksonModule;
import com.chaos.web.dict.DictionaryController;
import com.chaos.web.filter.CurrentSpanProvider;
import com.chaos.web.filter.TraceFilter;
import com.chaos.web.i18n.ErrorMessageResolver;
import com.chaos.web.i18n.MessageSourceErrorMessageResolver;
import com.chaos.web.idempotent.IdempotentResponseReplayFilter;
import com.chaos.web.push.PushController;
import com.chaos.web.push.PushService;
import com.chaos.web.push.SseConnectionRegistry;
import com.chaos.web.support.ClientIpResolver;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.Ordered;

/**
 * Web 自动装配测试。
 */
class ChaosWebAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosWebAutoConfiguration.class));

    @Test
    void shouldRegisterLocalDefaultsInDevelopmentMode() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosWebProperties.class);
            assertThat(context).hasBean("accessLogFilter");
            assertThat(context).hasSingleBean(RateLimiter.class);
            assertThat(context).hasSingleBean(IdempotentRepository.class);
            assertThat(context).hasSingleBean(ClientIpResolver.class);
        });
    }

    @Test
    void shouldSerializeUnsafeLongsAsStringsByDefault() {
        contextRunner.run(context -> {
            var builder = tools.jackson.databind.json.JsonMapper.builder();
            context.getBean("chaosSafeLongCustomizer",
                    org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer.class).customize(builder);
            String json = builder.build().writeValueAsString(java.util.Map.of("id", 1_869_000_000_000_000_000L,
                    "count", 12L));
            assertThat(json).contains("\"id\":\"1869000000000000000\"").contains("\"count\":12");
        });
        contextRunner.withPropertyValues("chaos.web.safe-long-serialization=false").run(context -> {
            var builder = tools.jackson.databind.json.JsonMapper.builder();
            context.getBean("chaosSafeLongCustomizer",
                    org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer.class).customize(builder);
            assertThat(builder.build().writeValueAsString(java.util.Map.of("id", 1_869_000_000_000_000_000L)))
                    .contains("\"id\":1869000000000000000");
        });
    }

    @Test
    void shouldDisableFailOnNullForPrimitivesByDefaultAndRespectExplicitOverride() {
        record SamplePayload(boolean flag, int count) {
        }
        contextRunner.run(context -> {
            var builder = tools.jackson.databind.json.JsonMapper.builder();
            context.getBean("chaosJacksonPrimitiveNullCustomizer",
                    org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer.class).customize(builder);
            SamplePayload parsed = builder.build().readValue("{}", SamplePayload.class);
            assertThat(parsed.flag()).isFalse();
            assertThat(parsed.count()).isZero();
        });
        contextRunner.withPropertyValues("chaos.web.fail-on-null-for-primitives=true").run(context -> {
            var builder = tools.jackson.databind.json.JsonMapper.builder();
            context.getBean("chaosJacksonPrimitiveNullCustomizer",
                    org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer.class).customize(builder);
            assertThat(builder.build().deserializationConfig()
                    .isEnabled(tools.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)).isTrue();
        });
    }

    @Test
    void shouldDisableRequestTimingWithTheSingleSwitch() {
        contextRunner.withPropertyValues("chaos.web.request-timing-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean("accessLogFilter"));
    }

    @Test
    void shouldNotApplyToNonServletApplications() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosWebAutoConfiguration.class))
                .run(context -> assertThat(context).doesNotHaveBean(ChaosWebProperties.class));
    }

    @Test
    void shouldDisableXssFilterByDefault() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean("xssFilter"));
        contextRunner.withPropertyValues("chaos.web.xss-enabled=true")
                .run(context -> assertThat(context).hasBean("xssFilter"));
    }

    @Test
    void shouldRejectLocalDefaultsInProductionMode() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("InMemoryRateLimiter"));
    }

    @Test
    void shouldOnlyWarnWhenFailFastDisabled() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.fail-fast=false")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void shouldAllowLocalDefaultsWhenMigrationOverrideIsEnabled() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.allow-unsafe-defaults=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RateLimiter.class);
                    assertThat(context).hasSingleBean(IdempotentRepository.class);
                });
    }

    @Test
    void shouldNotRegisterReplayComponentsByDefault() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(IdempotentRecordStore.class);
            assertThat(context).doesNotHaveBean("idempotentResponseReplayFilter");
            assertThat(context).doesNotHaveBean("idempotentPayloadCachingFilter");
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRegisterReplayAndPayloadDigestComponentsWhenEnabled() {
        contextRunner.withPropertyValues(
                        "chaos.web.idempotent.replay.enabled=true",
                        "chaos.web.idempotent.include-payload-digest=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(IdempotentRecordStore.class);
                    assertThat(context.getBean(IdempotentRecordStore.class))
                            .isInstanceOf(InMemoryIdempotentRecordStore.class);
                    FilterRegistrationBean<IdempotentResponseReplayFilter> registration =
                            context.getBean("idempotentResponseReplayFilter", FilterRegistrationBean.class);
                    assertThat(registration.getOrder()).isGreaterThan(SecurityFilterProperties.DEFAULT_FILTER_ORDER);
                    assertThat(context).hasBean("idempotentPayloadCachingFilter");
                });
    }

    @Test
    void shouldRejectInMemoryRecordStoreInProductionMode() {
        contextRunner.withPropertyValues(
                        "chaos.web.idempotent.replay.enabled=true",
                        "chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("InMemoryIdempotentRecordStore"));
    }

    @Test
    void shouldRejectInMemoryIdempotentRepositoryInProductionModeEvenWithDistributedRateLimiter() {
        contextRunner.withBean(RateLimiter.class, () -> context -> true)
                .withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .hasStackTraceContaining("InMemoryIdempotentRepository"));
    }

    @Test
    void shouldRegisterErrorMessageResolver() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ErrorMessageResolver.class);
            assertThat(context.getBean(ErrorMessageResolver.class))
                    .isInstanceOf(MessageSourceErrorMessageResolver.class);
        });
        contextRunner.withPropertyValues("chaos.web.i18n.enabled=false").run(context -> {
            assertThat(context.getBean(ErrorMessageResolver.class).resolve(CommonErrorCode.NOT_FOUND))
                    .isEqualTo("not found");
        });
    }

    @Test
    void shouldHonourFixedLocale() {
        contextRunner.withPropertyValues("chaos.web.i18n.default-locale=zh_CN").run(context -> {
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            try {
                assertThat(context.getBean(ErrorMessageResolver.class).resolve(CommonErrorCode.NOT_FOUND))
                        .isEqualTo("请求的资源不存在");
            } finally {
                LocaleContextHolder.resetLocaleContext();
            }
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldIntegrateWithMicrometerTracer() {
        contextRunner.withUserConfiguration(TracerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(CurrentSpanProvider.class);
                    CurrentSpanProvider provider = context.getBean(CurrentSpanProvider.class);
                    assertThat(provider.currentSpan())
                            .hasValue(new CurrentSpanProvider.SpanIds("4bf92f3577b34da6a3ce929d0e0e4736", "a1b2c3d4e5f60718"));
                    FilterRegistrationBean<TraceFilter> registration =
                            context.getBean("traceFilter", FilterRegistrationBean.class);
                    assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 2);
                });
    }

    @Test
    @SuppressWarnings("unchecked")
    void traceFilterShouldBeOutermostWithoutTracer() {
        contextRunner.run(context -> {
            FilterRegistrationBean<TraceFilter> registration =
                    context.getBean("traceFilter", FilterRegistrationBean.class);
            assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class TracerConfiguration {

        @Bean
        Tracer tracer() {
            Tracer tracer = mock(Tracer.class);
            Span span = mock(Span.class);
            TraceContext traceContext = mock(TraceContext.class);
            when(traceContext.traceId()).thenReturn("4bf92f3577b34da6a3ce929d0e0e4736");
            when(traceContext.spanId()).thenReturn("a1b2c3d4e5f60718");
            when(span.context()).thenReturn(traceContext);
            when(tracer.currentSpan()).thenReturn(span);
            return tracer;
        }
    }

    @Test
    void dictionaryShouldBeConfigurable() {
        contextRunner.withPropertyValues(
                        "chaos.web.dict.enums.demo_status=" + DemoStatus.class.getName(),
                        "chaos.web.dict.endpoint-enabled=true")
                .run(context -> {
                    assertThat(context.getBean(EnumDictionaryProvider.class).label("demo_status", "ON"))
                            .contains("启用");
                    assertThat(context).hasSingleBean(DictJacksonModule.class);
                    assertThat(context).hasSingleBean(DictionaryController.class);
                });
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(DictionaryController.class));
    }

    @Test
    void unknownDictionaryEnumShouldFailWithDiagnostic() {
        contextRunner.withPropertyValues("chaos.web.dict.enums.demo_status=com.example.Missing")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("chaos.web.dict.enums"));
    }

    enum DemoStatus implements DictEnum {
        ON;

        @Override
        public String code() {
            return "ON";
        }

        @Override
        public String label() {
            return "启用";
        }
    }

    @Test
    void pushShouldWireTicketStoreFilterAndPermitConnectPathInSecurity() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(PushService.class));
        contextRunner
                .withBean(ChaosSecurityProperties.class, ChaosSecurityProperties::new)
                .withPropertyValues(
                        "chaos.web.push.enabled=true",
                        "chaos.web.push.max-total-connections=256",
                        "chaos.web.push.ticket-ttl=45s")
                .run(context -> {
                    assertThat(context).hasSingleBean(PushService.class);
                    assertThat(context).hasSingleBean(PushController.class);
                    assertThat(context.getBean(PushRelay.class)).isInstanceOf(LocalPushRelay.class);
                    assertThat(context.getBean(PushTicketStore.class)).isInstanceOf(InMemoryPushTicketStore.class);
                    assertThat(context).hasBean("pushTicketAuthenticationFilter");
                    assertThat(context.getBean(SseConnectionRegistry.class).maxTotalConnections()).isEqualTo(256);
                    assertThat(context.getBean(ChaosSecurityProperties.class).getPermitAll())
                            .contains("/actuator/health/**", "/api/push/connect");
                });

        // 生产模式下未替换 InMemoryPushTicketStore 时阻断启动
        contextRunner
                .withBean(RateLimiter.class, () -> ctx -> true)
                .withBean(IdempotentRepository.class, () -> new IdempotentRepository() {
                    @Override
                    public boolean saveIfAbsent(String key, java.time.Duration ttl) {
                        return true;
                    }
                })
                .withBean(PushRelay.class, () -> new PushRelay() {
                    @Override
                    public void publish(com.chaos.core.push.PushMessage message) {
                    }

                    @Override
                    public void subscribe(java.util.function.Consumer<com.chaos.core.push.PushMessage> subscriber) {
                    }
                })
                .withPropertyValues(
                        "chaos.web.push.enabled=true",
                        "chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .hasStackTraceContaining("InMemoryPushTicketStore"));
    }

    @Test
    void pushConnectionGaugeShouldReportOpenConnections() {
        contextRunner.withPropertyValues("chaos.web.push.enabled=true")
                .run(context -> {
                    SimpleMeterRegistry registry = new SimpleMeterRegistry();
                    context.getBean("chaosPushConnectionsMeterBinder", MeterBinder.class).bindTo(registry);
                    context.getBean(SseConnectionRegistry.class).connect("t1", "u1");

                    assertThat(registry.get(ChaosMeterNames.PUSH_CONNECTIONS).gauge().value()).isEqualTo(1.0);
                });
    }

    @Test
    void pushSmartLifecycleShouldRunBeforeWebServerGracefulShutdownAndCloseActiveEmitters() {
        contextRunner.withPropertyValues("chaos.web.push.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(com.chaos.autoconfigure.support.ProductionSafetyEnforcer.class);
                    org.springframework.context.SmartLifecycle lifecycle =
                            context.getBean("chaosSseGracefulShutdownLifecycle",
                                    org.springframework.context.SmartLifecycle.class);
                    assertThat(lifecycle.getPhase())
                            .isEqualTo(org.springframework.context.SmartLifecycle.DEFAULT_PHASE)
                            .isGreaterThan(org.springframework.context.SmartLifecycle.DEFAULT_PHASE - 1024);

                    SseConnectionRegistry registry = context.getBean(SseConnectionRegistry.class);
                    registry.connect("t1", "u1");
                    assertThat(registry.connectionCount()).isEqualTo(1);

                    lifecycle.stop();
                    assertThat(lifecycle.isRunning()).isFalse();
                    assertThat(registry.connectionCount()).isZero();
                });
    }

    @Test
    void shouldRegisterConventionErrorCodeHttpStatusMapperWhenEnabled() {
        contextRunner.run(context -> assertThat(context)
                .doesNotHaveBean(com.chaos.web.exception.ErrorCodeHttpStatusMapper.class));

        contextRunner
                .withPropertyValues(
                        "chaos.web.error-status.enabled=true",
                        "chaos.web.error-status.prefixes[0]=COMMON_",
                        "chaos.web.error-status.prefixes[1]=REPORT_",
                        "chaos.web.error-status.exact-statuses[REPORT_STAGE_FORBIDDEN]=409",
                        "chaos.web.error-status.suffix-statuses[_LIMIT_EXCEEDED]=413",
                        "chaos.web.error-status.suffix-statuses[_UNAVAILABLE]=400")
                .run(context -> {
                    com.chaos.web.exception.ErrorCodeHttpStatusMapper mapper =
                            context.getBean(com.chaos.web.exception.ErrorCodeHttpStatusMapper.class);
                    assertThat(mapper.resolve("REPORT_TEMPLATE_NOT_FOUND"))
                            .isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);
                    assertThat(mapper.resolve("REPORT_STAGE_FORBIDDEN"))
                            .isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
                    assertThat(mapper.resolve("REPORT_FILE_LIMIT_EXCEEDED"))
                            .isEqualTo(org.springframework.http.HttpStatus.valueOf(413));
                    assertThat(mapper.resolve("REPORT_SOURCE_UNAVAILABLE"))
                            .isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
                    assertThat(mapper.resolve("COMMON_TENANT_ACCESS_FORBIDDEN"))
                            .isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
                    assertThat(mapper.resolve("OTHER_NOT_FOUND")).isNull();
                });
    }
}
