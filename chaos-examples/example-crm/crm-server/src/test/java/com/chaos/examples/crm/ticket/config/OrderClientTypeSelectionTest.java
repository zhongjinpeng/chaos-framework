package com.chaos.examples.crm.ticket.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.examples.crm.ticket.client.OrderRemoteClient;
import com.chaos.examples.crm.ticket.client.impl.FeignOrderRemoteClientImpl;
import com.chaos.examples.crm.ticket.client.impl.RestOrderRemoteClientImpl;
import com.chaos.examples.order.api.client.OrderApiClient;
import com.chaos.http.client.ServiceHttpClients;
import com.chaos.http.client.ServiceRestClients;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.client.RestTemplateBuilder;

/**
 * 验证 {@code example.order-client.type} 按配置在 OpenFeign 与 {@code @HttpExchange} 两种远程订单客户端之间切换。
 *
 * @author Michael
 * @since 1.0.0
 */
class OrderClientTypeSelectionTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(OrderClientConfiguration.class, FeignOrderRemoteClientImpl.class)
            .withBean(OrderApiClient.class, () -> mock(OrderApiClient.class))
            .withBean(ServiceRestClients.class,
                    () -> new ServiceRestClients(new ServiceHttpClients(new RestTemplateBuilder())));

    @Test
    void shouldUseFeignClientByDefault() {
        contextRunner.run(context -> assertThat(context)
                .hasSingleBean(OrderRemoteClient.class)
                .getBean(OrderRemoteClient.class).isInstanceOf(FeignOrderRemoteClientImpl.class));
    }

    @Test
    void shouldUseFeignClientWhenTypeIsFeign() {
        contextRunner.withPropertyValues("example.order-client.type=feign")
                .run(context -> assertThat(context.getBean(OrderRemoteClient.class))
                        .isInstanceOf(FeignOrderRemoteClientImpl.class));
    }

    @Test
    void shouldUseHttpExchangeClientWhenConfigured() {
        contextRunner.withPropertyValues(
                        "example.order-client.type=http-exchange",
                        "example.order-client.base-url=http://127.0.0.1:18081")
                .run(context -> {
                    assertThat(context).hasSingleBean(OrderRemoteClient.class);
                    assertThat(context).doesNotHaveBean(FeignOrderRemoteClientImpl.class);
                    assertThat(context.getBean(OrderRemoteClient.class)).isInstanceOf(RestOrderRemoteClientImpl.class);
                });
    }
}
