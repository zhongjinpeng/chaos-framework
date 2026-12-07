package com.chaos.autoconfigure.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.ServiceErrorTranslator;
import com.chaos.http.client.ServiceHttpClients;
import com.chaos.http.client.ServiceRestClients;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ChaosFeignErrorDecoder;
import com.chaos.http.client.feign.ChaosFeignResultDecoder;
import com.chaos.http.client.feign.ChaosResilientFeignClient;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.trace.feign.TraceFeignRequestInterceptor;
import feign.Client;
import feign.codec.Decoder;
import feign.codec.ErrorDecoder;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Cloud starter 自动装配测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosCloudAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    ChaosCloudAutoConfiguration.class
            ));

    @Test
    void shouldRegisterFeignAdaptersRestClientsAndHttpClientsByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ServiceHttpClients.class);
            assertThat(context).hasSingleBean(ServiceRestClients.class);
            assertThat(context).hasSingleBean(TraceFeignRequestInterceptor.class);
            assertThat(context).doesNotHaveBean(ServiceTokenFeignInterceptor.class);
            assertThat(context).hasSingleBean(ServiceErrorTranslator.class);
            assertThat(context).getBean(ErrorDecoder.class).isInstanceOf(ChaosFeignErrorDecoder.class);
            assertThat(context).getBean(Decoder.class).isInstanceOf(ChaosFeignResultDecoder.class);
        });
    }

    @Test
    void shouldRegisterServiceTokenFeignInterceptorWhenTokenProviderPresent() {
        contextRunner
                .withBean(ServiceTokenProvider.class, RequestBearerTokenProvider::new)
                .run(context -> assertThat(context).hasSingleBean(ServiceTokenFeignInterceptor.class));
    }

    @Test
    void shouldSkipResultUnwrapDecoderWhenDisabled() {
        contextRunner.withPropertyValues("chaos.cloud.feign.unwrap-result=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(ChaosFeignResultDecoder.class);
                    assertThat(context).hasSingleBean(ChaosFeignErrorDecoder.class);
                });
    }

    @Test
    void shouldSeparateFeignAndHttpClientResilienceRegistriesAndApplyPerServiceOverrides() {
        contextRunner
                .withPropertyValues(
                        "chaos.cloud.resilience.max-concurrent-calls=20",
                        "chaos.cloud.resilience.services.order-service.max-concurrent-calls=5",
                        "chaos.cloud.resilience.services.order-service.failure-rate-threshold-pct=80")
                .withBean(Client.class, () -> new Client.Default(null, null))
                .run(context -> {
                    assertThat(context).hasBean("chaosCloudResilienceRegistry");
                    assertThat(context).hasBean("chaosHttpClientResilienceRegistry");
                    ResilienceRegistry feignRegistry =
                            context.getBean("chaosCloudResilienceRegistry", ResilienceRegistry.class);
                    ResilienceRegistry httpRegistry =
                            context.getBean("chaosHttpClientResilienceRegistry", ResilienceRegistry.class);
                    assertThat(feignRegistry).isNotSameAs(httpRegistry);
                    assertThat(feignRegistry.getSourceTag()).isEqualTo("feign");
                    assertThat(httpRegistry.getSourceTag()).isEqualTo("http-client");
                    assertThat(feignRegistry.guard("order-service").policy().maxConcurrentCalls()).isEqualTo(5);
                    assertThat(feignRegistry.guard("order-service").policy().failureRateThresholdPct()).isEqualTo(80);
                    assertThat(httpRegistry.guard("other-service").policy().maxConcurrentCalls()).isEqualTo(20);
                    assertThat(context.getBean(Client.class)).isInstanceOf(ChaosResilientFeignClient.class);
                });

        contextRunner
                .withPropertyValues("chaos.cloud.resilience.enabled=false")
                .withBean(Client.class, () -> new Client.Default(null, null))
                .run(context -> {
                    assertThat(context).doesNotHaveBean("chaosCloudResilienceRegistry");
                    assertThat(context).doesNotHaveBean("chaosHttpClientResilienceRegistry");
                    assertThat(context.getBean(Client.class)).isNotInstanceOf(ChaosResilientFeignClient.class);
                });
    }
}
