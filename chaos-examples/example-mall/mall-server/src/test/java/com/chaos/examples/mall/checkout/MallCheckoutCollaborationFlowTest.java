package com.chaos.examples.mall.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.result.PageResult;
import com.chaos.examples.mall.checkout.application.command.SubmitCheckoutCommand;
import com.chaos.examples.mall.checkout.application.port.OrderPlacement;
import com.chaos.examples.mall.checkout.application.saga.CheckoutSaga;
import com.chaos.examples.mall.checkout.application.service.CheckoutApplicationService;
import com.chaos.examples.mall.checkout.infrastructure.client.adapter.FeignOrderRemoteAdapter;
import com.chaos.examples.mall.checkout.infrastructure.client.adapter.RestClientOrderRemoteAdapter;
import com.chaos.examples.order.api.client.OrderHttpApi;
import com.chaos.examples.mall.checkout.interfaces.rest.CheckoutController;
import com.chaos.examples.mall.checkout.interfaces.rest.request.SubmitCheckoutRequest;
import com.chaos.examples.mall.checkout.interfaces.rest.response.CheckoutResponse;
import com.chaos.examples.mall.inventory.application.service.InventoryApplicationService;
import com.chaos.examples.mall.inventory.interfaces.facade.InventoryFacadeImpl;
import com.chaos.examples.mall.inventory.facade.InventoryFacade;
import com.chaos.examples.mall.inventory.facade.command.ReserveStockCommand;
import com.chaos.examples.mall.inventory.facade.event.StockReleasedEvent;
import com.chaos.examples.mall.inventory.facade.event.StockReservedEvent;
import com.chaos.examples.mall.promotion.application.service.PromotionApplicationService;
import com.chaos.examples.mall.promotion.interfaces.facade.PromotionFacadeImpl;
import com.chaos.examples.order.api.client.OrderApiClient;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import com.chaos.http.client.ServiceHttpClients;
import com.chaos.http.client.ServiceRestClients;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.process.saga.SagaCoordinator;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.service.event.TransactionalDomainEventPublisher;
import com.chaos.trace.TraceContext;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 验证商城服务内多子模块协同（门面同步调用 + 进程内领域事件解耦）以及跨服务调用外部订单服务（OpenFeign + {@code @HttpExchange} + Saga 补偿）。
 *
 * @author Michael
 * @since 1.0.0
 */
class MallCheckoutCollaborationFlowTest {

    @Test
    void shouldCollaborateAcrossInternalSubmodulesAndInvokeRemoteOrderApi() {
        PromotionApplicationService promotion = new PromotionApplicationService();
        PromotionFacadeImpl promotionModule = new PromotionFacadeImpl(promotion);
        ApplicationEventPublisher inProcessBus = event -> {
            if (event instanceof StockReservedEvent reserved) {
                promotion.onStockReserved(reserved);
            }
        };
        InventoryFacadeImpl inventoryModule = new InventoryFacadeImpl(new InventoryApplicationService(
                new TransactionalDomainEventPublisher(inProcessBus)));

        OrderApiClient stubOrderFeignClient = new OrderApiClient() {
            @Override
            public PageResult<OrderDTO> pageOrders(long current, long size) {
                return new PageResult<>(List.of(), 0, current, size);
            }

            @Override
            public OrderDTO createOrder(CreateOrderApiRequest request) {
                return new OrderDTO(
                        9001L,
                        request.orderNo(),
                        "tenant-a",
                        request.buyerId(),
                        request.amount(),
                        OrderDTO.STATUS_CREATED,
                        LocalDateTime.of(2026, 12, 4, 16, 0));
            }

            @Override
            public OrderDTO getByOrderNo(String orderNo) {
                throw new UnsupportedOperationException("checkout 流程不查询订单");
            }
        };

        LoginUser buyer = new LoginUser("10001", "alice", "tenant-a", Set.of("user"), Set.of("checkout:submit"));
        CheckoutApplicationService appService = checkoutService(
                promotionModule, inventoryModule, new FeignOrderRemoteAdapter(stubOrderFeignClient), buyer);
        CheckoutController controller = new CheckoutController(appService);

        CheckoutResponse response = controller.submit(new SubmitCheckoutRequest(
                "MALL-20261204-001", "SKU-BOOK-JAVA", 2, new BigDecimal("100.00"), "VIP10"));

        assertThat(response.originalAmount()).isEqualByComparingTo("200.00");
        assertThat(response.discountAmount()).isEqualByComparingTo("20.00");
        assertThat(response.payableAmount()).isEqualByComparingTo("180.00");
        assertThat(inventoryModule.availableQuantity("tenant-a", "SKU-BOOK-JAVA")).isEqualTo(98);
        // 库存按租户隔离：tenant-a 的预占不影响其他租户
        assertThat(inventoryModule.availableQuantity("tenant-b", "SKU-BOOK-JAVA")).isEqualTo(100);
        assertThat(promotionModule.hotSaleCounter("SKU-BOOK-JAVA")).isEqualTo(2);
        assertThat(response.remoteOrderId()).isEqualTo(9001L);
        assertThat(response.remoteOrderStatus()).isEqualTo("CREATED");
    }

    @Test
    void shouldCompensateLocalInventoryWhenRemoteOrderServiceFails() {
        PromotionApplicationService promotion = new PromotionApplicationService();
        PromotionFacadeImpl promotionModule = new PromotionFacadeImpl(promotion);
        InventoryApplicationService inventory = new InventoryApplicationService(event -> {
            if (event instanceof StockReservedEvent reserved) {
                promotion.onStockReserved(reserved);
            } else if (event instanceof StockReleasedEvent released) {
                promotion.onStockReleased(released);
            }
        });
        inventory.seedStock("tenant-a", "SKU-LIMITED", 5);
        InventoryFacadeImpl inventoryModule = new InventoryFacadeImpl(inventory);

        LoginUser buyer = new LoginUser("10001", "alice", "tenant-a", Set.of("user"), Set.of("checkout:submit"));
        CheckoutApplicationService appService = checkoutService(
                promotionModule,
                inventoryModule,
                (orderNo, buyerId, payableAmount) -> {
                    throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "远程订单服务熔断打开");
                },
                buyer);

        assertThatThrownBy(() -> appService.submitCheckout(
                new SubmitCheckoutCommand("MALL-FAIL-001", "SKU-LIMITED", 3, new BigDecimal("50.00"), null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("远程订单服务熔断打开");

        assertThat(inventoryModule.availableQuantity("tenant-a", "SKU-LIMITED")).isEqualTo(5);
        // 补偿释放后，基于预占事件累计的热销计数必须同步回退
        assertThat(promotionModule.hotSaleCounter("SKU-LIMITED")).isZero();
    }

    @Test
    void inventoryShouldBeIsolatedPerTenant() {
        InventoryApplicationService inventory = new InventoryApplicationService(
                new TransactionalDomainEventPublisher(event -> {
                }));
        inventory.seedStock("tenant-a", "SKU-LIMITED", 2);
        InventoryFacadeImpl inventoryModule = new InventoryFacadeImpl(inventory);

        inventoryModule.reserve(new ReserveStockCommand("ORD-A-1", "tenant-a", "SKU-LIMITED", 2));

        assertThat(inventoryModule.availableQuantity("tenant-a", "SKU-LIMITED")).isZero();
        assertThat(inventoryModule.availableQuantity("tenant-b", "SKU-LIMITED")).isZero();
        assertThatThrownBy(() -> inventoryModule.reserve(
                new ReserveStockCommand("ORD-B-1", "tenant-b", "SKU-LIMITED", 1)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("SKU-LIMITED");
        assertThatThrownBy(() -> inventoryModule.reserve(
                new ReserveStockCommand("ORD-X-1", " ", "SKU-BOOK-JAVA", 1)))
                .isInstanceOf(BizException.class);
    }

    private static CheckoutApplicationService checkoutService(PromotionFacadeImpl promotionModule,
            InventoryFacade inventoryModule, OrderPlacement orderPlacement, LoginUser buyer) {
        return new CheckoutApplicationService(
                promotionModule,
                () -> Optional.of(buyer),
                new SagaCoordinator(),
                CheckoutSaga.definition(inventoryModule, orderPlacement, context -> "", json -> null));
    }

    @Test
    void shouldInvokeRemoteOrderViaHttpExchangeWithW3cTraceAndServiceToken() throws Exception {
        AtomicReference<String> receivedTraceparent = new AtomicReference<>();
        AtomicReference<String> receivedAuthHeader = new AtomicReference<>();

        HttpServer remoteOrderStubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        remoteOrderStubServer.createContext("/api/orders/create", exchange -> {
            receivedTraceparent.set(exchange.getRequestHeaders().getFirst("traceparent"));
            receivedAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String jsonBody = """
                    {
                      "code": "0",
                      "message": "OK",
                      "data": {
                        "id": 9002,
                        "orderNo": "MALL-HTTP-002",
                        "tenantId": "tenant-a",
                        "buyerId": "10001",
                        "amount": 99.00,
                        "status": "CREATED",
                        "createdAt": "2026-12-04T16:05:00"
                      }
                    }
                    """;
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        remoteOrderStubServer.start();

        try {
            int port = remoteOrderStubServer.getAddress().getPort();
            ServiceRestClients restClients = new ServiceRestClients(
                    new ServiceHttpClients(RestClient.builder()),
                    new ServiceTokenProvider() {
                        @Override
                        public String token() {
                            return "svc-internal-token-demo";
                        }

                        @Override
                        public void invalidate() {
                        }
                    });
            OrderHttpApi proxy = restClients.createProxy(
                    OrderHttpApi.class, "http://127.0.0.1:" + port, 1500, 3000);
            RestClientOrderRemoteAdapter httpAdapter = new RestClientOrderRemoteAdapter(proxy);

            TraceContext.start(
                    "4bf92f3577b34da6a3ce929d0e0e4736",
                    "00f067aa0ba902b7",
                    "tenant-a",
                    "10001",
                    "example-mall-service");
            try {
                var created = httpAdapter.createRemoteOrder("MALL-HTTP-002", "10001", new BigDecimal("99.00"));
                assertThat(created.orderId()).isEqualTo(9002L);
                assertThat(created.status()).isEqualTo("CREATED");
            } finally {
                TraceContext.clear();
            }

            assertThat(receivedTraceparent.get()).startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-");
            assertThat(receivedAuthHeader.get()).isEqualTo("Bearer svc-internal-token-demo");
        } finally {
            remoteOrderStubServer.stop(0);
        }
    }
}
