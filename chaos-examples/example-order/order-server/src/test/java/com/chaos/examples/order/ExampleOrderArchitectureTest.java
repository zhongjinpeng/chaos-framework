package com.chaos.examples.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.test.architecture.DddArchitectureAssertions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 订单服务 DDD 分层与命名约束验证。
 */
class ExampleOrderArchitectureTest {

    private static final Path SOURCE_ROOT = Path.of("src/main/java");

    private static final Path BASE_DIR = SOURCE_ROOT.resolve("com/chaos/examples/order");

    @Test
    void shouldFollowDddLayeredArchitecture() {
        DddArchitectureAssertions.assertLayeredArchitecture(SOURCE_ROOT, "com.chaos.examples.order");
        DddArchitectureAssertions.assertApplicationPortsImplementedOnlyInInfrastructure(
                SOURCE_ROOT, "com.chaos.examples.order");
        DddArchitectureAssertions.assertWritePortsDoNotAcceptApplicationResults(
                SOURCE_ROOT, "com.chaos.examples.order");
        DddArchitectureAssertions.assertApplicationContractsDoNotDependOnServices(
                SOURCE_ROOT, "com.chaos.examples.order");
        DddArchitectureAssertions.assertApplicationServiceHelpersArePackagePrivate(
                SOURCE_ROOT, "com.chaos.examples.order");
        DddArchitectureAssertions.assertResultsDoNotExposeDomainModels(
                SOURCE_ROOT, "com.chaos.examples.order");
    }

    /**
     * 领域模型（含状态枚举）不得泄漏到接口层响应和持久化对象：接口层经由 application.result 的编码字段输出，
     * PO 只保存字符串编码，枚举映射集中在 persistence.converter。
     */
    @Test
    void interfacesAndPersistenceObjectsShouldNotDependOnDomainModel() throws IOException {
        List<String> violations = new ArrayList<>();
        violations.addAll(importsOf(BASE_DIR.resolve("interfaces"), ".domain."));
        violations.addAll(importsOf(BASE_DIR.resolve("infrastructure/persistence/po"), ".domain."));

        assertThat(violations).as("接口层与 PO 不应依赖领域层").isEmpty();
    }

    /**
     * Spring 装配类归属 infrastructure.config，服务根包下不再保留独立的 config 包。
     */
    @Test
    void springConfigurationShouldLiveInInfrastructureConfig() {
        assertThat(BASE_DIR.resolve("config")).doesNotExist();
        assertThat(BASE_DIR.resolve("infrastructure/config/ExampleOrderConfiguration.java")).exists();
    }

    /**
     * 写模型仓储与读模型查询端口由不同实现类承担。
     */
    @Test
    void writeRepositoryShouldNotImplementQueryPort() throws IOException {
        Path persistenceDir = BASE_DIR.resolve("infrastructure/persistence");
        String write = Files.readString(persistenceDir.resolve("repository/OrderRepositoryImpl.java"));
        String read = Files.readString(persistenceDir.resolve("query/OrderQueriesImpl.java"));

        assertThat(write).contains("implements OrderRepository {").doesNotContain("OrderQueries,");
        assertThat(read).contains("implements OrderQueries {").doesNotContain("domain.repository");
    }

    private static List<String> importsOf(Path directory, String forbidden) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Files.readAllLines(file).stream()
                        .map(String::trim)
                        .filter(line -> line.startsWith("import ") && line.contains(forbidden))
                        .forEach(line -> violations.add(file + ": " + line));
            }
        }
        return violations;
    }
}
