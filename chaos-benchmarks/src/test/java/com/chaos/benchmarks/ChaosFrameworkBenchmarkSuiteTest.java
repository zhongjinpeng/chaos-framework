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
 * <p>默认只断言正确性（防击穿只加载一次、指标完整且自洽）。吞吐量取决于机器负载，共享 CI 上的噪声会让
 * 阈值断言随机失败，因此吞吐下限只在显式传入系统属性 {@value #MIN_THROUGHPUT_PROPERTY}（每秒操作数）时才检查，
 * 例如在专用压测机上运行 {@code -Dchaos.benchmarks.min-throughput=1000}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosFrameworkBenchmarkSuiteTest {

    static final String MIN_THROUGHPUT_PROPERTY = "chaos.benchmarks.min-throughput";

    @Test
    void shouldExecuteCoreBenchmarksAndVerifySingleFlightStampedeProtection() throws Exception {
        int loaderCalls = ChaosFrameworkBenchmarkSuite.verifySingleFlightStampedeProtection(16);
        assertThat(loaderCalls).isEqualTo(1);

        List<BenchmarkMetric> metrics = ChaosFrameworkBenchmarkSuite.runAll();
        assertThat(metrics).hasSize(8);
        String minThroughput = System.getProperty(MIN_THROUGHPUT_PROPERTY);
        for (BenchmarkMetric metric : metrics) {
            assertThat(metric.throughputOpsPerSec()).isPositive();
            assertThat(metric.p99Nanos()).isGreaterThanOrEqualTo(metric.p50Nanos());
            if (minThroughput != null && !minThroughput.isBlank()) {
                assertThat(metric.throughputOpsPerSec())
                        .as("throughput of %s", metric.name())
                        .isGreaterThan(Double.parseDouble(minThroughput.trim()));
            }
        }

        String markdown = ChaosFrameworkBenchmarkSuite.renderMarkdownReport(metrics);
        Path reportPath = Path.of("target", "benchmark-results.md");
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, markdown, StandardCharsets.UTF_8);
        assertThat(ChaosFrameworkBenchmarkSuite.lastBlackhole()).isNotNull();
    }
}
