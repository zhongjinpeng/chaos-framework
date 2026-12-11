package com.chaos.test.architecture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

class DddArchitectureAssertionsTest {

    @TempDir
    private Path sourceRoot;

    @Test
    void acceptsSeparatedBoundaryObjects() throws IOException {
        write("com/example/order/domain/Order.java", "package com.example.order.domain; public class Order {}");
        write("com/example/order/application/command/CreateOrderCommand.java",
                "package com.example.order.application.command; public record CreateOrderCommand(String id) {}");
        write("com/example/order/application/query/OrderQuery.java",
                "package com.example.order.application.query; public record OrderQuery(String id) {}");
        write("com/example/order/application/result/OrderResult.java",
                "package com.example.order.application.result; public record OrderResult(String id) {}");
        write("com/example/order/interfaces/rest/request/OrderRequest.java",
                "package com.example.order.interfaces.rest.request; public record OrderRequest(String id) {}");
        write("com/example/order/interfaces/rest/response/OrderResponse.java",
                "package com.example.order.interfaces.rest.response; public record OrderResponse(String id) {}");

        assertDoesNotThrow(() -> DddArchitectureAssertions.assertLayeredArchitecture(
                sourceRoot, "com.example.order"));
    }

    @Test
    void rejectsPersistenceTypeInDomain() throws IOException {
        write("com/example/order/domain/OrderPO.java",
                "package com.example.order.domain; import com.baomidou.mybatisplus.annotation.TableName; "
                        + "public class OrderPO {}");

        assertThrows(AssertionFailedError.class, () -> DddArchitectureAssertions.assertLayeredArchitecture(
                sourceRoot, "com.example.order"));
    }

    @Test
    void modularBoundariesShouldAllowFacadeAndRejectInternalImports() throws IOException {
        write("com/example/app/inventory/facade/InventoryFacade.java",
                "package com.example.app.inventory.facade; public interface InventoryFacade {}");
        write("com/example/app/inventory/domain/Inventory.java",
                "package com.example.app.inventory.domain; public class Inventory {}");
        write("com/example/app/order/application/OrderService.java",
                "package com.example.app.order.application;\n"
                        + "import com.example.app.inventory.facade.InventoryFacade;\n"
                        + "public class OrderService {}\n");

        assertDoesNotThrow(() -> DddArchitectureAssertions.assertModularBoundaries(
                sourceRoot, "com.example.app", List.of("order", "inventory")));

        write("com/example/app/order/application/BadOrderService.java",
                "package com.example.app.order.application;\n"
                        + "import com.example.app.inventory.domain.Inventory;\n"
                        + "public class BadOrderService {}\n");

        assertThrows(AssertionFailedError.class, () -> DddArchitectureAssertions.assertModularBoundaries(
                sourceRoot, "com.example.app", List.of("order", "inventory")));
    }

    @Test
    void ignoresRecordKeywordInsideCommentsAndRejectsInfrastructureImportInInterfaces() throws IOException {
        write("com/example/commented/application/OrderApplicationService.java",
                "package com.example.commented.application;\n"
                        + "/** This service processes a record in the database. */\n"
                        + "public class OrderApplicationService {}\n");
        write("com/example/commented/interfaces/rest/OrderController.java",
                "package com.example.commented.interfaces.rest;\n"
                        + "// Do not embed a record in Controller\n"
                        + "public class OrderController {}\n");

        assertDoesNotThrow(() -> DddArchitectureAssertions.assertLayeredArchitecture(
                sourceRoot, "com.example.commented"));

        write("com/example/commented/interfaces/rest/LeakyController.java",
                "package com.example.commented.interfaces.rest;\n"
                        + "import com.example.commented.infrastructure.persistence.po.OrderPO;\n"
                        + "public class LeakyController {}\n");

        assertThrows(AssertionFailedError.class, () -> DddArchitectureAssertions.assertLayeredArchitecture(
                sourceRoot, "com.example.commented"));
    }

    @Test
    void acceptsConventionalWriteReadSplitLayout() throws IOException {
        writeCompliantOrderContext();

        assertDoesNotThrow(() -> DddArchitectureAssertions.assertLayeredArchitecture(sourceRoot, "com.example.order"));
    }

    @Test
    void rejectsFlatDomainModelAndReadMethodsOnAggregateRepository() throws IOException {
        writeCompliantOrderContext();
        write("com/example/order/domain/model/OrderStatus.java",
                "package com.example.order.domain.model; public enum OrderStatus { CREATED }");
        write("com/example/order/domain/repository/OrderQueryRepository.java",
                "package com.example.order.domain.repository;\n"
                        + "import com.chaos.core.result.PageResult;\n"
                        + "public interface OrderQueryRepository { PageResult<String> page(); }");
        write("com/example/order/domain/repository/PaymentRepository.java",
                "package com.example.order.domain.repository;\npublic interface PaymentRepository { }");
        write("com/example/order/domain/event/OrderPaid.java", "package com.example.order.domain.event; record OrderPaid() {}");

        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> DddArchitectureAssertions.assertLayeredArchitecture(sourceRoot, "com.example.order"));
        assertContains(error, "OrderStatus.java 领域模型应放在 domain/model/<聚合名小写>/");
        assertContains(error, "OrderQueryRepository.java 读侧查询应放在 application/port/*Queries");
        assertContains(error, "聚合仓储不得引用分页或读模型类型: PageResult");
        assertContains(error, "PaymentRepository.java 聚合仓储应继承");
        assertContains(error, "OrderPaid.java 应以 Event 结尾");
    }

    @Test
    void rejectsDomainEnumLeakingIntoInterfacesPersistenceAndResult() throws IOException {
        writeCompliantOrderContext();
        write("com/example/order/interfaces/rest/response/OrderStatusResponse.java",
                "package com.example.order.interfaces.rest.response;\n"
                        + "import com.example.order.domain.model.order.OrderStatus;\n"
                        + "public record OrderStatusResponse(OrderStatus status) {}");
        write("com/example/order/infrastructure/persistence/po/PaymentPO.java",
                "package com.example.order.infrastructure.persistence.po;\n"
                        + "import com.example.order.domain.model.order.OrderStatus;\n"
                        + "public class PaymentPO { private OrderStatus status; }");
        write("com/example/order/application/result/OrderStatusResult.java",
                "package com.example.order.application.result;\n"
                        + "import com.example.order.domain.model.order.OrderStatus;\n"
                        + "public record OrderStatusResult(String orderNo, OrderStatus status) {}");

        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> DddArchitectureAssertions.assertLayeredArchitecture(sourceRoot, "com.example.order"));
        assertContains(error, "OrderStatusResponse.java 接口层禁止依赖领域层");
        assertContains(error, "PaymentPO.java PO 禁止依赖领域层");
        assertContains(error, "OrderStatusResult.java Result 字段不得使用领域枚举 OrderStatus");
    }

    @Test
    void rejectsMixedRepositoryImplementationsLayerInversionAndMisplacedConfiguration() throws IOException {
        writeCompliantOrderContext();
        write("com/example/order/infrastructure/persistence/repository/OrderReadWriteRepositoryImpl.java",
                "package com.example.order.infrastructure.persistence.repository;\n"
                        + "import com.example.order.application.port.OrderQueries;\n"
                        + "import com.example.order.domain.repository.OrderRepository;\n"
                        + "public class OrderReadWriteRepositoryImpl implements OrderRepository, OrderQueries {}");
        write("com/example/order/infrastructure/persistence/query/PaymentQueriesImpl.java",
                "package com.example.order.infrastructure.persistence.query;\n"
                        + "import com.example.order.domain.repository.OrderRepository;\n"
                        + "public class PaymentQueriesImpl {}");
        write("com/example/order/infrastructure/persistence/query/PaymentReader.java",
                "package com.example.order.infrastructure.persistence.query; public class PaymentReader {}");
        write("com/example/order/application/service/PaymentApplicationService.java",
                "package com.example.order.application.service;\n"
                        + "import com.example.order.infrastructure.persistence.mapper.OrderMapper;\n"
                        + "public class PaymentApplicationService {}");
        write("com/example/order/application/port/PaymentRemotePort.java",
                "package com.example.order.application.port; public interface PaymentRemotePort {}");
        write("com/example/order/application/port/OrderQueryRepository.java",
                "package com.example.order.application.port; public interface OrderQueryRepository {}");
        write("com/example/order/config/OrderConfiguration.java",
                "package com.example.order.config;\n@Configuration(proxyBeanMethods = false)\npublic class OrderConfiguration {}");

        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> DddArchitectureAssertions.assertLayeredArchitecture(sourceRoot, "com.example.order"));
        assertContains(error, "OrderReadWriteRepositoryImpl.java 聚合写仓储实现不得同时实现读端口");
        assertContains(error, "PaymentQueriesImpl.java 读端口实现不得同时实现聚合写仓储");
        assertContains(error, "PaymentReader.java 应以 QueriesImpl 结尾");
        assertContains(error, "PaymentApplicationService.java 应用层禁止依赖基础设施层或接口层");
        assertContains(error, "PaymentRemotePort.java application/port 端口按职责命名");
        assertContains(error, "OrderQueryRepository.java application/port 端口按职责命名");
        assertContains(error, "OrderConfiguration.java Spring @Configuration 应放在 infrastructure/config");
    }

    @Test
    void crossModuleAccessShouldOnlyGoThroughFacade() throws IOException {
        write("com/example/app/inventory/facade/InventoryFacade.java",
                "package com.example.app.inventory.facade;\n"
                        + "import com.example.app.inventory.facade.dto.StockDTO;\n"
                        + "public interface InventoryFacade { StockDTO reserve(); }");
        write("com/example/app/inventory/facade/dto/StockDTO.java",
                "package com.example.app.inventory.facade.dto; public record StockDTO(String sku) {}");
        write("com/example/app/inventory/facade/event/StockReservedEvent.java",
                "package com.example.app.inventory.facade.event; public record StockReservedEvent(String sku) {}");
        write("com/example/app/inventory/interfaces/facade/InventoryFacadeImpl.java",
                "package com.example.app.inventory.interfaces.facade;\n"
                        + "import com.example.app.inventory.facade.InventoryFacade;\n"
                        + "public class InventoryFacadeImpl implements InventoryFacade {}");
        write("com/example/app/checkout/application/service/CheckoutApplicationService.java",
                "package com.example.app.checkout.application.service;\n"
                        + "import com.example.app.inventory.facade.InventoryFacade;\n"
                        + "import com.example.app.inventory.facade.event.StockReservedEvent;\n"
                        + "public class CheckoutApplicationService {}");

        assertDoesNotThrow(() -> DddArchitectureAssertions.assertCrossModuleAccessOnlyViaFacade(
                sourceRoot, "com.example.app", List.of("inventory", "checkout")));

        write("com/example/app/checkout/application/service/CheckoutQueryService.java",
                "package com.example.app.checkout.application.service;\n"
                        + "import com.example.app.inventory.interfaces.rest.InventoryController;\n"
                        + "public class CheckoutQueryService {}");
        write("com/example/app/inventory/facade/dto/LeakyDTO.java",
                "package com.example.app.inventory.facade.dto;\n"
                        + "import com.example.app.inventory.domain.model.sku.Sku;\n"
                        + "public record LeakyDTO(Sku sku) {}");
        write("com/example/app/inventory/facade/InventoryFacadeImpl.java",
                "package com.example.app.inventory.facade; public class InventoryFacadeImpl {}");

        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> DddArchitectureAssertions.assertCrossModuleAccessOnlyViaFacade(
                        sourceRoot, "com.example.app", List.of("inventory", "checkout")));
        assertContains(error, "CheckoutQueryService.java 跨业务包只允许依赖 inventory.facade");
        assertContains(error, "LeakyDTO.java facade 只能暴露");
        assertContains(error, "inventory/facade/InventoryFacadeImpl.java 门面实现 *FacadeImpl 应放在 interfaces/facade");
        assertContains(error, "facade/InventoryFacadeImpl.java facade 根包类型应以 Facade 结尾");
    }

    @Test
    void externalApiTypesShouldStayInsideAdapters() throws IOException {
        write("com/example/mall/checkout/application/port/OrderPlacement.java",
                "package com.example.mall.checkout.application.port;\n"
                        + "import com.example.mall.checkout.application.port.dto.RemoteOrderDTO;\n"
                        + "public interface OrderPlacement { RemoteOrderDTO create(); }");
        write("com/example/mall/checkout/infrastructure/client/adapter/FeignOrderRemoteAdapter.java",
                "package com.example.mall.checkout.infrastructure.client.adapter;\n"
                        + "import com.example.order.api.dto.OrderDTO;\n"
                        + "public class FeignOrderRemoteAdapter {}");
        write("com/example/mall/checkout/interfaces/messaging/OrderCreatedListener.java",
                "package com.example.mall.checkout.interfaces.messaging;\n"
                        + "import com.example.order.api.event.OrderCreatedIntegrationEvent;\n"
                        + "public class OrderCreatedListener {}");

        assertDoesNotThrow(() -> DddArchitectureAssertions.assertExternalApiConfinedToAdapters(
                sourceRoot, "com.example.mall.checkout", List.of("com.example.order.api")));

        write("com/example/mall/checkout/application/service/CheckoutApplicationService.java",
                "package com.example.mall.checkout.application.service;\n"
                        + "import com.example.order.api.dto.OrderDTO;\n"
                        + "public class CheckoutApplicationService {}");

        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> DddArchitectureAssertions.assertExternalApiConfinedToAdapters(
                        sourceRoot, "com.example.mall.checkout", List.of("com.example.order.api")));
        assertContains(error, "CheckoutApplicationService.java 外部契约类型只允许出现在适配器中");
        assertTrue(!error.getMessage().contains("FeignOrderRemoteAdapter"), error::getMessage);
    }

    @Test
    void remoteAdaptersShouldBeSelectedByPropertyInsteadOfPrimary() throws IOException {
        write("com/example/mall/checkout/infrastructure/client/adapter/RestOrderRemoteAdapter.java",
                "package com.example.mall.checkout.infrastructure.client.adapter;\n"
                        + "/** Do not use @Primary here. */\n"
                        + "@ConditionalOnProperty(name = \"mall.order-client\", havingValue = \"rest\")\n"
                        + "public class RestOrderRemoteAdapter {}");

        assertDoesNotThrow(() -> DddArchitectureAssertions.assertRemoteAdaptersSelectedByProperty(
                sourceRoot, "com.example.mall.checkout"));

        write("com/example/mall/checkout/infrastructure/client/adapter/FeignOrderRemoteAdapter.java",
                "package com.example.mall.checkout.infrastructure.client.adapter;\n"
                        + "@Primary\n@Component\npublic class FeignOrderRemoteAdapter {}");

        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> DddArchitectureAssertions.assertRemoteAdaptersSelectedByProperty(
                        sourceRoot, "com.example.mall.checkout"));
        assertContains(error, "FeignOrderRemoteAdapter.java 远程适配器禁止 @Primary");
    }

    private void writeCompliantOrderContext() throws IOException {
        write("com/example/order/domain/model/order/Order.java",
                "package com.example.order.domain.model.order;\n"
                        + "import com.chaos.domain.model.AggregateRoot;\n"
                        + "public class Order extends AggregateRoot<Long> { private OrderStatus status; }");
        write("com/example/order/domain/model/order/OrderStatus.java",
                "package com.example.order.domain.model.order;\n"
                        + "public enum OrderStatus { CREATED; public String code() { return name(); } }");
        write("com/example/order/domain/model/shared/Money.java",
                "package com.example.order.domain.model.shared; public record Money(long cents) {}");
        write("com/example/order/domain/repository/OrderRepository.java",
                "package com.example.order.domain.repository;\n"
                        + "import com.chaos.domain.repository.Repository;\n"
                        + "import com.example.order.domain.model.order.Order;\n"
                        + "/** 不提供分页，读侧见 OrderQueries 返回 OrderResult。 */\n"
                        + "public interface OrderRepository extends Repository<Order, Long> {}");
        write("com/example/order/domain/event/OrderCreatedEvent.java",
                "package com.example.order.domain.event; public record OrderCreatedEvent(String id) {}");
        write("com/example/order/application/port/OrderQueries.java",
                "package com.example.order.application.port;\n"
                        + "import com.chaos.core.result.PageResult;\n"
                        + "import com.example.order.application.result.OrderResult;\n"
                        + "public interface OrderQueries { PageResult<OrderResult> page(); }");
        write("com/example/order/application/port/PaymentGateway.java",
                "package com.example.order.application.port; public interface PaymentGateway {}");
        write("com/example/order/application/port/dto/RemotePaymentDTO.java",
                "package com.example.order.application.port.dto; public record RemotePaymentDTO(String id) {}");
        write("com/example/order/application/result/OrderResult.java",
                "package com.example.order.application.result;\n"
                        + "import com.example.order.domain.model.order.Order;\n"
                        + "public record OrderResult(String orderNo, String status) {\n"
                        + "    public static OrderResult from(Order order) { return new OrderResult(\"\", \"\"); }\n}");
        write("com/example/order/application/service/OrderApplicationService.java",
                "package com.example.order.application.service;\n"
                        + "import com.example.order.application.port.OrderQueries;\n"
                        + "import com.example.order.domain.repository.OrderRepository;\n"
                        + "public class OrderApplicationService {}");
        write("com/example/order/interfaces/rest/OrderController.java",
                "package com.example.order.interfaces.rest;\n"
                        + "import com.example.order.application.service.OrderApplicationService;\n"
                        + "public class OrderController {}");
        write("com/example/order/interfaces/rest/response/OrderResponse.java",
                "package com.example.order.interfaces.rest.response;\n"
                        + "import com.example.order.application.result.OrderResult;\n"
                        + "public record OrderResponse(String orderNo, String status) {}");
        write("com/example/order/infrastructure/persistence/po/OrderPO.java",
                "package com.example.order.infrastructure.persistence.po; public class OrderPO { private String status; }");
        write("com/example/order/infrastructure/persistence/converter/OrderConverter.java",
                "package com.example.order.infrastructure.persistence.converter;\n"
                        + "import com.example.order.domain.model.order.OrderStatus;\n"
                        + "public final class OrderConverter {}");
        write("com/example/order/infrastructure/persistence/repository/OrderRepositoryImpl.java",
                "package com.example.order.infrastructure.persistence.repository;\n"
                        + "import com.example.order.domain.repository.OrderRepository;\n"
                        + "public class OrderRepositoryImpl implements OrderRepository {}");
        write("com/example/order/infrastructure/persistence/query/OrderQueriesImpl.java",
                "package com.example.order.infrastructure.persistence.query;\n"
                        + "import com.example.order.application.port.OrderQueries;\n"
                        + "public class OrderQueriesImpl implements OrderQueries {}");
        write("com/example/order/infrastructure/config/OrderConfiguration.java",
                "package com.example.order.infrastructure.config;\n"
                        + "@Configuration(proxyBeanMethods = false)\npublic class OrderConfiguration {}");
        write("com/example/order/infrastructure/config/OrderProperties.java",
                "package com.example.order.infrastructure.config;\n"
                        + "@ConfigurationProperties(prefix = \"order\")\npublic class OrderProperties {}");
    }

    private static void assertContains(AssertionFailedError error, String expected) {
        assertTrue(error.getMessage().contains(expected), () -> "缺少违规信息 [" + expected + "]:\n" + error.getMessage());
    }

    private void write(String relativePath, String source) throws IOException {
        Path file = sourceRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
