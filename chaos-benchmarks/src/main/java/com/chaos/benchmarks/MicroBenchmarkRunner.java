package com.chaos.benchmarks;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;

/**
 * 零外部依赖的高精度微基准测试执行器。
 *
 * <p>支持多线程并发预热（触发真实锁竞争下的 JIT C1/C2 编译稳定）、{@link CountDownLatch} 同步发令起跑、
 * 批量摊销采样计时（降低短操作上的 {@code System.nanoTime()} 系统调用噪声）、分位数延迟统计
 * （{@code p50} / {@code p95} / {@code p99}）以及基于 {@link ThreadMXBean} 的单次操作堆内存分配字节估算。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class MicroBenchmarkRunner {

    private static final int DEFAULT_AMORTIZED_BATCH_SIZE = 16;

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
     * 执行多线程预热与同步发令并发基准采样（自动启用自适应批量摊销计时）。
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
        int adaptiveBatch = measureIterationsPerThread >= DEFAULT_AMORTIZED_BATCH_SIZE * 10
                ? DEFAULT_AMORTIZED_BATCH_SIZE
                : 1;
        return run(name, threads, warmupIterationsPerThread, measureIterationsPerThread, adaptiveBatch, action);
    }

    /**
     * 执行多线程预热、{@link CountDownLatch} 同步发令起跑与指定批量摊销大小的并发基准采样。
     *
     * @param name 场景名称
     * @param threads 并发线程数
     * @param warmupIterationsPerThread 每线程预热迭代次数
     * @param measureIterationsPerThread 每线程正式测量操作次数
     * @param sampleBatchSize 每次 {@code nanoTime} 计时包裹的连续操作批大小
     * @param action 被测操作
     * @return 量化指标快照
     */
    public static BenchmarkMetric run(
            String name,
            int threads,
            int warmupIterationsPerThread,
            int measureIterationsPerThread,
            int sampleBatchSize,
            IntConsumer action) {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(action, "action must not be null");
        int workerThreads = Math.max(1, threads);
        int warmupIters = Math.max(0, warmupIterationsPerThread);
        int measureIters = Math.max(1, measureIterationsPerThread);
        int batchSize = Math.max(1, Math.min(sampleBatchSize, measureIters));

        ExecutorService pool = Executors.newFixedThreadPool(workerThreads);
        try {
            if (warmupIters > 0) {
                runWarmupPhase(pool, workerThreads, warmupIters, action);
            }

            CountDownLatch readyLatch = new CountDownLatch(workerThreads);
            CountDownLatch startLatch = new CountDownLatch(1);
            CountDownLatch doneLatch = new CountDownLatch(workerThreads);
            List<Future<WorkerSample>> futures = new ArrayList<>(workerThreads);
            for (int t = 0; t < workerThreads; t++) {
                final int threadOffset = t * measureIters;
                Callable<WorkerSample> workerTask = () -> {
                    readyLatch.countDown();
                    startLatch.await();
                    try {
                        return executeWorker(measureIters, batchSize, threadOffset, action);
                    } finally {
                        doneLatch.countDown();
                    }
                };
                futures.add(pool.submit(workerTask));
            }

            readyLatch.await();
            long wallStart = System.nanoTime();
            startLatch.countDown();
            doneLatch.await();
            long wallElapsedNanos = Math.max(1L, System.nanoTime() - wallStart);

            long totalOps = (long) workerThreads * measureIters;
            List<long[]> sampleArrays = new ArrayList<>(workerThreads);
            int totalSamples = 0;
            long totalAllocBytes = 0L;
            boolean allocSupported = true;
            for (Future<WorkerSample> future : futures) {
                WorkerSample sample = future.get();
                sampleArrays.add(sample.amortizedLatenciesNanos());
                totalSamples += sample.amortizedLatenciesNanos().length;
                if (sample.allocatedBytes() >= 0) {
                    totalAllocBytes += sample.allocatedBytes();
                } else {
                    allocSupported = false;
                }
            }
            long[] allLatencies = new long[totalSamples];
            int cursor = 0;
            for (long[] arr : sampleArrays) {
                System.arraycopy(arr, 0, allLatencies, cursor, arr.length);
                cursor += arr.length;
            }
            Arrays.sort(allLatencies);
            double opsPerSec = (totalOps * 1_000_000_000.0) / wallElapsedNanos;
            long bytesPerOp = allocSupported ? (totalAllocBytes / Math.max(1L, totalOps)) : -1L;
            return new BenchmarkMetric(
                    name,
                    workerThreads,
                    totalOps,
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

    private static void runWarmupPhase(
            ExecutorService pool, int workerThreads, int warmupIterationsPerThread, IntConsumer action)
            throws Exception {
        CountDownLatch readyLatch = new CountDownLatch(workerThreads);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<?>> warmupFutures = new ArrayList<>(workerThreads);
        for (int t = 0; t < workerThreads; t++) {
            final int offset = t * warmupIterationsPerThread;
            warmupFutures.add(pool.submit(() -> {
                readyLatch.countDown();
                try {
                    startLatch.await();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int i = 0; i < warmupIterationsPerThread; i++) {
                    action.accept(offset + i);
                }
            }));
        }
        readyLatch.await();
        startLatch.countDown();
        for (Future<?> future : warmupFutures) {
            future.get();
        }
    }

    private static WorkerSample executeWorker(int iterations, int batchSize, int offset, IntConsumer action) {
        int sampleCount = (iterations + batchSize - 1) / batchSize;
        long[] amortizedLatencies = new long[sampleCount];
        long allocBefore = currentThreadAllocatedBytes();
        int sampleIndex = 0;
        for (int i = 0; i < iterations; i += batchSize) {
            int currentBatch = Math.min(batchSize, iterations - i);
            long t0 = System.nanoTime();
            for (int b = 0; b < currentBatch; b++) {
                action.accept(offset + i + b);
            }
            long elapsed = Math.max(0L, System.nanoTime() - t0);
            amortizedLatencies[sampleIndex++] = elapsed / currentBatch;
        }
        long allocAfter = currentThreadAllocatedBytes();
        long allocDelta = (allocBefore >= 0 && allocAfter >= allocBefore) ? (allocAfter - allocBefore) : -1L;
        return new WorkerSample(amortizedLatencies, allocDelta);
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

    private record WorkerSample(long[] amortizedLatenciesNanos, long allocatedBytes) {
    }
}
