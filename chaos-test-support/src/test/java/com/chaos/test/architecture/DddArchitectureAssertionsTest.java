package com.chaos.test.architecture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    private void write(String relativePath, String source) throws IOException {
        Path file = sourceRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
