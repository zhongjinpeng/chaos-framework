package com.chaos.architecture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 生产配置拆分管理端口后 Prometheus 必须能抓取指标。
 *
 * <p>Spring Security 的过滤器链对 Servlet 应用的管理端口同样生效，不放行时抓取返回 401 / 403，看板与告警会全部失效。
 * 网关是 WebFlux 应用，管理端口不经过业务过滤器，不需要放行。</p>
 */
class ProductionMetricsScrapeTest {

    @Test
    void servletProductionConfigurationsShouldPermitPrometheusOnManagementPort() throws IOException {
        Path root = ProjectModel.projectRoot();
        List<Path> configurations;
        try (Stream<Path> files = Stream.of("chaos-examples", "chaos-archetypes", "chaos-docs/src/main/resources")
                .map(root::resolve).flatMap(ProductionMetricsScrapeTest::walk)) {
            configurations = files.filter(path -> path.endsWith("application-prod.yml"))
                    .filter(path -> !path.toString().contains("/target/") && !path.toString().contains("gateway"))
                    .toList();
        }
        assertFalse(configurations.isEmpty(), "没有找到生产配置");
        List<String> violations = new ArrayList<>();
        for (Path configuration : configurations) {
            String content = Files.readString(configuration);
            if (content.contains("port: 9090") && !content.contains("- /actuator/prometheus")) {
                violations.add(root.relativize(configuration).toString());
            }
        }
        assertTrue(violations.isEmpty(), () -> "生产配置未放行 /actuator/prometheus:\n" + String.join("\n", violations));
    }

    private static Stream<Path> walk(Path directory) {
        try {
            return Files.walk(directory);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
