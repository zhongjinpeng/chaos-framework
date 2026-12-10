package com.chaos.autoconfigure.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.autoconfigure.web.reactive.ChaosWebReactiveAutoConfiguration;
import com.chaos.http.client.ClientCredentialsTokenProvider;
import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.web.reactive.client.ReactiveClientCredentialsTokenProvider;
import com.chaos.web.reactive.client.ReactiveServiceTokenExchangeFilterFunction;
import com.chaos.web.reactive.client.ReactiveServiceTokenProvider;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Servlet 与 WebFlux 服务令牌配置化装配测试。
 */
class ServiceTokenAutoConfigurationTest {

    private final WebApplicationContextRunner servlet = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosCloudAutoConfiguration.class));

    private final ReactiveWebApplicationContextRunner reactive = new ReactiveWebApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("org.springframework.cloud.gateway"))
            .withConfiguration(AutoConfigurations.of(ChaosWebReactiveAutoConfiguration.class))
            // 2.0.0 起 chaos.security.enabled 默认开启，未配置 JWK 的用例显式关闭资源服务器鉴权
            .withPropertyValues("chaos.security.enabled=false");

    @Test
    void servletShouldSelectProviderByMode() {
        servlet.run(context -> assertThat(context).doesNotHaveBean(ServiceTokenProvider.class)
                .doesNotHaveBean(ServiceTokenFeignInterceptor.class));
        servlet.withPropertyValues("chaos.cloud.service-token.mode=relay")
                .run(context -> assertThat(context).hasSingleBean(RequestBearerTokenProvider.class)
                        .hasSingleBean(ServiceTokenFeignInterceptor.class));
        for (String spelling : List.of("client-credentials", "client_credentials", "CLIENT_CREDENTIALS")) {
            servlet.withPropertyValues(credentials("chaos.cloud.service-token", spelling))
                    .run(context -> assertThat(context).hasSingleBean(ClientCredentialsTokenProvider.class)
                            .hasSingleBean(ServiceTokenFeignInterceptor.class));
        }
        servlet.withPropertyValues("chaos.cloud.service-token.mode=client-credentials")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("chaos.cloud.service-token"));
    }

    @Test
    void reactiveShouldAttachTokenFilterOnlyToLoadBalancedBuilder() {
        reactive.run(context -> assertThat(context).doesNotHaveBean(ReactiveServiceTokenProvider.class));
        reactive.withPropertyValues(credentials("chaos.cloud.service-token", "client_credentials"))
                .run(context -> {
                    assertThat(context).hasSingleBean(ReactiveClientCredentialsTokenProvider.class);
                    List<ExchangeFilterFunction> filters = new ArrayList<>();
                    context.getBean("loadBalancedWebClientBuilder", WebClient.Builder.class).filters(filters::addAll);
                    assertThat(filters).filteredOn(ReactiveServiceTokenExchangeFilterFunction.class::isInstance).hasSize(1);

                    List<ExchangeFilterFunction> external = new ArrayList<>();
                    WebClient.Builder builder = WebClient.builder();
                    context.getBean("chaosReactiveWebClientCustomizer",
                            org.springframework.boot.web.reactive.function.client.WebClientCustomizer.class)
                            .customize(builder);
                    builder.filters(external::addAll);
                    assertThat(external).noneMatch(ReactiveServiceTokenExchangeFilterFunction.class::isInstance);
                });
    }

    @Test
    void reactiveRelayShouldRequireAuthentication() {
        reactive.withPropertyValues("chaos.cloud.service-token.mode=relay")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("chaos.security.enabled"));
    }

    private static String[] credentials(String prefix, String mode) {
        return new String[] {prefix + ".mode=" + mode, prefix + ".auth-server-url=http://auth:9000",
                prefix + ".client-id=svc", prefix + ".client-secret=secret"};
    }
}
