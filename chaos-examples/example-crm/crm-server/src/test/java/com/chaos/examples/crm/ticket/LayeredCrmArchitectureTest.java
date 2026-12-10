package com.chaos.examples.crm.ticket;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chaos.test.architecture.LayeredArchitectureAssertions;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 校验单个 {@code crm-server} 内三个业务包（{@code customer}、{@code points}、{@code ticket}）
 * 的传统四层（{@code LAYERED}）职责规范、全大写 {@code *DTO/*VO} 命名、同服务跨包调用边界与单向无环约束。
 *
 * @author Michael
 * @since 1.0.0
 */
class LayeredCrmArchitectureTest {

    @Test
    void allCrmPackagesShouldFollowFourTierLayeredConventions() {
        Path mainJava = resolveMainJava();

        LayeredArchitectureAssertions.assertFourTierStructure(mainJava, "com.chaos.examples.crm.customer");
        LayeredArchitectureAssertions.assertFourTierStructure(mainJava, "com.chaos.examples.crm.points");
        LayeredArchitectureAssertions.assertFourTierStructure(mainJava, "com.chaos.examples.crm.ticket");
    }

    @Test
    void crmSiblingPackagesShouldNeverBypassServiceInterfaceAndRemainAcyclic() throws IOException {
        Path mainJava = resolveMainJava();

        // 1. ticket 与 points 只允许引用兄弟业务包的 service 接口与 model.{dto,vo,event}，严禁直连兄弟 mapper/entity/service.impl
        LayeredArchitectureAssertions.assertSiblingModuleBoundaries(
                mainJava.resolve("com/chaos/examples/crm/ticket"),
                List.of("com.chaos.examples.crm.customer", "com.chaos.examples.crm.points"));
        LayeredArchitectureAssertions.assertSiblingModuleBoundaries(
                mainJava.resolve("com/chaos/examples/crm/points"),
                List.of("com.chaos.examples.crm.customer"));
        // 坐席助手只通过各业务包的 service 接口与 model 调用业务，不直连 mapper/entity
        LayeredArchitectureAssertions.assertSiblingModuleBoundaries(
                mainJava.resolve("com/chaos/examples/crm/assistant"),
                List.of("com.chaos.examples.crm.customer", "com.chaos.examples.crm.points",
                        "com.chaos.examples.crm.ticket"));

        // 2. 单向无环约束：customer 不得反向依赖 points/ticket；points 不得反向依赖 ticket
        List<String> cycleViolations = new ArrayList<>();
        assertForbiddenImports(
                mainJava.resolve("com/chaos/examples/crm/customer"),
                List.of("com.chaos.examples.crm.points.", "com.chaos.examples.crm.ticket.",
                        "com.chaos.examples.crm.assistant."),
                cycleViolations);
        assertForbiddenImports(
                mainJava.resolve("com/chaos/examples/crm/points"),
                List.of("com.chaos.examples.crm.ticket."),
                cycleViolations);
        assertTrue(cycleViolations.isEmpty(), () -> "同服务业务包存在反向循环依赖:\n" + String.join("\n", cycleViolations));
    }

    /**
     * 防腐层约束：订单服务契约的 DTO / 请求类型只允许出现在 {@code ticket.client.impl} 中完成转换，
     * 其余代码只使用 CRM 自有模型（如 {@code ticket.client.dto.RemoteOrderDTO}）。
     */
    @Test
    void orderApiDtosShouldOnlyBeUsedInsideTicketClientImpl() throws IOException {
        Path mainJava = resolveMainJava();
        Path crmRoot = mainJava.resolve("com/chaos/examples/crm");
        Path allowed = crmRoot.resolve("ticket/client/impl");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(crmRoot)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java") && !p.startsWith(allowed)).toList()) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("import com.chaos.examples.order.api.dto.")
                            || trimmed.startsWith("import com.chaos.examples.order.api.request.")) {
                        violations.add(file + " -> " + trimmed);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "订单服务契约 DTO 只能在 ticket.client.impl 内转换为 CRM 自有模型:\n" + String.join("\n", violations));
    }

    private static Path resolveMainJava() {
        Path local = Path.of("src/main/java");
        if (Files.isDirectory(local)) {
            return local;
        }
        return Path.of("chaos-examples/example-crm/crm-server/src/main/java");
    }

    private static void assertForbiddenImports(
            Path dir, List<String> forbiddenPrefixes, List<String> violations) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String trimmed = line.trim();
                    if (!trimmed.startsWith("import ")) {
                        continue;
                    }
                    for (String prefix : forbiddenPrefixes) {
                        if (trimmed.startsWith("import " + prefix)) {
                            violations.add(file + " -> " + trimmed);
                        }
                    }
                }
            }
        }
    }
}
