package com.chaos.benchmarks;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;

/**
 * 零外部依赖的高精度微基准测试执行器。
 *
 * <p>支持预热轮次（JIT C1/C2 编译稳定）、多线程并发吞吐测量、基于 {@code System.nanoTime()} 的分位数延迟统计
 * （{@code p50} / {@code p95} / {@code p99}）以及基于 {@link ThreadMXBean} 的单次操作堆内存分配字节估算。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class MicroBenchmarkRunner {

    private MicroBenchmarkRunner() {
    }

    /**
     * 单项基准测试量化结果快照。
     *
     * @param name 基准场景名称
     * @param threads 并发工作线程数
     * @param totalOps 正式测量阶段完成的总操作次数
     * @param throughputOpsPerSec 吞吐量（ops/sec）
     * @param p50Nanos 中位数延迟（纳秒）
     * @param p95Nanos P95 尾部延迟（纳秒）
     * @param p99Nanos P99 尾部延迟（纳秒）
     * @param allocatedBytesPerOp 平均每次操作分配堆字节数（不可用时为 {@code -1}）
     * @author Michael
     * @since 1.0.0
     */
    public record BenchmarkMetric(
            String name,
            int threads,
            long totalOps,
            double throughputOpsPerSec,
            long p50Nanos,
            long p95Nanos,
            long p99Nanos,
            long allocatedBytesPerOp
    ) {

        /**
         * 格式化为 Markdown 表格行。
         *
         * @return Markdown 行文本
         */
        public String toMarkdownRow() {
            return String.format(
                    Locale.ROOT,
                    "| %s | %d | %,d | %,.0f | %.2f | %.2f | %.2f | %s |",
                    name,
                    threads,
                    totalOps,
                    throughputOpsPerSec,
                    p50Nanos / 1_000.0,
                    p95Nanos / 1_000.0,
                    p99Nanos / 1_000.0,
                    allocatedBytesPerOp >= 0 ? Long.toString(allocatedBytesPerOp) : "N/A");
        }
    }

    /**
     * 执行预热与正式并发基准采样。
     *
     * @param name 场景名称
     * @param threads 并发线程数
     * @param warmupIterationsPerThread 每线程预热迭代次数
     * @param measureIterationsPerThread 每线程正式采样迭代次数
     * @param action 被测操作（入参为递增序号以消除死代码消除）
     * @return 量化指标快照
     */
    public static BenchmarkMetric run(
            String name,
            int threads,
            int warmupIterationsPerThread,
            int measureIterationsPerThread,
            IntConsumer action) {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(action, "action must not be null");
        int workerThreads = Math.max(1, threads);
        for (int i = 0; i < warmupIterationsPerThread; i++) {
            action.accept(i);
        }

        ExecutorService pool = Executors.newFixedThreadPool(workerThreads);
        try {
            List<Callable<WorkerSample>> tasks = new ArrayList<>(workerThreads);
            for (int t = 0; t < workerThreads; t++) {
                final int threadOffset = t * measureIterationsPerThread;
                tasks.add(() -> executeWorker(measureIterationsPerThread, threadOffset, action));
            }
            long wallStart = System.nanoTime();
            List<Future<WorkerSample>> futures = pool.invokeAll(tasks);
            long wallElapsedNanos = Math.max(1L, System.nanoTime() - wallStart);

            int totalSamples = workerThreads * measureIterationsPerThread;
            long[] allLatencies = new long[totalSamples];
            int cursor = 0;
            long totalAllocBytes = 0L;
            boolean allocSupported = true;
            for (Future<WorkerSample> future : futures) {
                WorkerSample sample = future.get();
                System.arraycopy(sample.latenciesNanos(), 0, allLatencies, cursor, sample.latenciesNanos().length);
                cursor += sample.latenciesNanos().length;
                if (sample.allocatedBytes() >= 0) {
                    totalAllocBytes += sample.allocatedBytes();
                } else {
                    allocSupported = false;
                }
            }
            Arrays.sort(allLatencies);
            double opsPerSec = (totalSamples * 1_000_000_000.0) / wallElapsedNanos;
            long bytesPerOp = allocSupported ? (totalAllocBytes / Math.max(1, totalSamples)) : -1L;
            return new BenchmarkMetric(
                    name,
                    workerThreads,
                    totalSamples,
                    opsPerSec,
                    percentile(allLatencies, 0.50),
                    percentile(allLatencies, 0.95),
                    percentile(allLatencies, 0.99),
                    bytesPerOp);
        } catch (Exception ex) {
            throw new IllegalStateException("Benchmark failed: " + name, ex);
        } finally {
            pool.shutdownNow();
        }
    }

    private static WorkerSample executeWorker(int iterations, int offset, IntConsumer action) {
        long[] latencies = new long[iterations];
        long allocBefore = currentThreadAllocatedBytes();
        for (int i = 0; i < iterations; i++) {
            long t0 = System.nanoTime();
            action.accept(offset + i);
            latencies[i] = System.nanoTime() - t0;
        }
        long allocAfter = currentThreadAllocatedBytes();
        long allocDelta = (allocBefore >= 0 && allocAfter >= allocBefore) ? (allocAfter - allocBefore) : -1L;
        return new WorkerSample(latencies, allocDelta);
    }

    private static long percentile(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0L;
        }
        int idx = (int) Math.min(sorted.length - 1, Math.max(0, Math.ceil(sorted.length * p) - 1));
        return sorted[idx];
    }

    private static long currentThreadAllocatedBytes() {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean sunBean
                && sunBean.isThreadAllocatedMemorySupported()
                && sunBean.isThreadAllocatedMemoryEnabled()) {
            return sunBean.getThreadAllocatedBytes(Thread.currentThread().threadId());
        }
        return -1L;
    }

    private record WorkerSample(long[] latenciesNanos, long allocatedBytes) {
    }
}
