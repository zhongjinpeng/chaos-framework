package com.chaos.examples.mall.checkout;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chaos.test.architecture.DddArchitectureAssertions;
import com.chaos.test.architecture.MapperSqlConventions;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 校验单个 {@code mall-server} 内多业务包（{@code inventory}、{@code promotion}、{@code checkout}）的
 * DDD 分层边界、门面访问约束与单向无环依赖规则。
 *
 * @author Michael
 * @since 1.0.0
 */
class MallCheckoutArchitectureTest {

    @Test
    void checkoutPackageShouldFollowDddLayering() {
        Path mainJava = resolveMainJava();
        DddArchitectureAssertions.assertLayeredArchitecture(
                mainJava,
                "com.chaos.examples.mall.checkout");
        DddArchitectureAssertions.assertApplicationPortsImplementedOnlyInInfrastructure(
                mainJava, "com.chaos.examples.mall");
        DddArchitectureAssertions.assertWritePortsDoNotAcceptApplicationResults(
                mainJava, "com.chaos.examples.mall");
        DddArchitectureAssertions.assertApplicationContractsDoNotDependOnServices(
                mainJava, "com.chaos.examples.mall");
        DddArchitectureAssertions.assertApplicationServiceHelpersArePackagePrivate(
                mainJava, "com.chaos.examples.mall");
        DddArchitectureAssertions.assertResultsDoNotExposeDomainModels(
                mainJava, "com.chaos.examples.mall");
    }

    @Test
    void intraServicePackagesShouldOnlyCollaborateViaFacadeAndRemainAcyclic() throws IOException {
        Path mainJava = resolveMainJava();

        // 1. 跨业务包只能通过 facade 协作，禁止穿透对方 application / domain / infrastructure
        DddArchitectureAssertions.assertModularBoundaries(
                mainJava,
                "com.chaos.examples.mall",
                List.of("inventory", "promotion", "checkout"));

        DddArchitectureAssertions.assertRootPackagesDoNotCoupleModules(
                mainJava, "com.chaos.examples.mall", List.of("inventory", "promotion", "checkout"));
        MapperSqlConventions.assertNoJdbcAccess(mainJava);

        // 2. 单向无环约束：底层 inventory 不得反向依赖 promotion/checkout；promotion 不得反向依赖 checkout
        List<String> cycleViolations = new ArrayList<>();
        assertForbiddenImports(
                mainJava.resolve("com/chaos/examples/mall/inventory"),
                List.of("com.chaos.examples.mall.promotion.", "com.chaos.examples.mall.checkout."),
                cycleViolations);
        assertForbiddenImports(
                mainJava.resolve("com/chaos/examples/mall/promotion"),
                List.of("com.chaos.examples.mall.checkout."),
                cycleViolations);
        assertTrue(cycleViolations.isEmpty(), () -> "同服务业务包存在反向循环依赖:\n" + String.join("\n", cycleViolations));
    }

    private static Path resolveMainJava() {
        Path local = Path.of("src/main/java");
        if (Files.isDirectory(local)) {
            return local;
        }
        return Path.of("chaos-examples/example-mall/mall-server/src/main/java");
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
