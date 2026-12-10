package com.chaos.examples.mall.checkout.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.application.port.dto.RemoteOrderDTO;
import com.chaos.examples.mall.checkout.infrastructure.client.adapter.FeignOrderRemoteAdapter;
import com.chaos.examples.mall.checkout.infrastructure.client.adapter.RestClientOrderRemoteAdapter;
import com.chaos.examples.order.api.client.OrderApiClient;
import com.chaos.http.client.ServiceHttpClients;
import com.chaos.http.client.ServiceRestClients;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.client.RestTemplateBuilder;

/**
 * 验证 {@code example.order-client.type} 按配置在 OpenFeign 与 {@code @HttpExchange} 两种远程订单适配器之间切换。
 *
 * @author Michael
 * @since 1.0.0
 */
class OrderClientTypeSelectionTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(CheckoutRemoteClientConfiguration.class, FeignOrderRemoteAdapter.class)
            .withBean(OrderApiClient.class, () -> mock(OrderApiClient.class))
            .withBean(ServiceRestClients.class,
                    () -> new ServiceRestClients(new ServiceHttpClients(new RestTemplateBuilder())));

    @Test
    void shouldUseFeignAdapterWhenTypeIsMissing() {
        contextRunner.run(context -> assertThat(context)
                .hasSingleBean(OrderRemotePort.class)
                .getBean(OrderRemotePort.class).isInstanceOf(FeignOrderRemoteAdapter.class));
    }

    @Test
    void shouldUseFeignAdapterWhenTypeIsFeign() {
        contextRunner.withPropertyValues("example.order-client.type=feign")
                .run(context -> assertThat(context.getBean(OrderRemotePort.class))
                        .isInstanceOf(FeignOrderRemoteAdapter.class));
    }

    @Test
    void shouldUseHttpExchangeAdapterWithIdempotencyKeyWhenConfigured() throws Exception {
        AtomicReference<String> idempotencyKey = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/create", exchange -> {
            idempotencyKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            byte[] body = """
                    {"code":"0","message":"OK","data":{"id":31,"orderNo":"MALL-31","tenantId":"tenant-a",
                    "buyerId":"10001","amount":12.50,"status":"CREATED","createdAt":"2026-12-04T16:05:00"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            contextRunner.withPropertyValues(
                            "example.order-client.type=http-exchange",
                            "example.order-client.base-url=http://127.0.0.1:" + server.getAddress().getPort())
                    .run(context -> {
                        assertThat(context).hasSingleBean(OrderRemotePort.class);
                        assertThat(context).doesNotHaveBean(FeignOrderRemoteAdapter.class);
                        OrderRemotePort port = context.getBean(OrderRemotePort.class);
                        assertThat(port).isInstanceOf(RestClientOrderRemoteAdapter.class);

                        RemoteOrderDTO created = port.createRemoteOrder("MALL-31", "10001", new BigDecimal("12.50"));
                        assertThat(created.orderId()).isEqualTo(31L);
                    });
        } finally {
            server.stop(0);
        }
        assertThat(idempotencyKey.get()).startsWith("mall-");
    }
}
