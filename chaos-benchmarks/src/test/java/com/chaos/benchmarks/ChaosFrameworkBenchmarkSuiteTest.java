package com.chaos.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.benchmarks.MicroBenchmarkRunner.BenchmarkMetric;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 执行框架核心热路径微基准压测并将真实测量指标写入 {@code target/benchmark-results.md}。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosFrameworkBenchmarkSuiteTest {

    @Test
    void shouldExecuteCoreBenchmarksAndVerifySingleFlightStampedeProtection() throws Exception {
        int loaderCalls = ChaosFrameworkBenchmarkSuite.verifySingleFlightStampedeProtection(16);
        assertThat(loaderCalls).isEqualTo(1);

        List<BenchmarkMetric> metrics = ChaosFrameworkBenchmarkSuite.runAll();
        assertThat(metrics).hasSize(6);
        for (BenchmarkMetric metric : metrics) {
            assertThat(metric.throughputOpsPerSec()).isGreaterThan(1_000.0);
            assertThat(metric.p99Nanos()).isGreaterThanOrEqualTo(metric.p50Nanos());
        }

        String markdown = ChaosFrameworkBenchmarkSuite.renderMarkdownReport(metrics);
        Path reportPath = Path.of("target", "benchmark-results.md");
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, markdown, StandardCharsets.UTF_8);
        assertThat(ChaosFrameworkBenchmarkSuite.lastBlackhole()).isNotNull();
    }
}
