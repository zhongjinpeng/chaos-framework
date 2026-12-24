package com.chaos.service.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.chaos.core.context.RequestContext;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.exception.BizException;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.excel.ExcelDocument;
import com.chaos.excel.ExcelExports;
import com.chaos.excel.ExcelImports;
import com.chaos.excel.annotation.ExcelColumn;
import com.chaos.service.task.actuate.FileTaskOpsEndpoint;
import com.chaos.storage.local.LocalObjectStorageClient;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link FileTaskService} 测试：使用 H2 任务表与本地文件对象存储。
 *
 * @author Michael
 * @since 1.0.0
 */
class FileTaskServiceTest {

    @TempDir
    Path storageRoot;

    private FileTaskService fileTaskService;

    private JdbcFileTaskRepository repository;

    private LocalObjectStorageClient storage;

    private JdbcTemplate jdbcTemplate;

    private DriverManagerDataSource dataSource;

    private final List<String> recordedMetrics = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:file_task_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        ResourceDatabasePopulator populator =
                new ResourceDatabasePopulator(new ClassPathResource("db/chaos-file-task-schema-h2.sql"));
        populator.execute(dataSource);
        // 再次执行验证 IF NOT EXISTS 幂等性
        populator.execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        repository = new JdbcFileTaskRepository(jdbcTemplate, "chaos_file_task");
        storage = new LocalObjectStorageClient(storageRoot);
        fileTaskService = new FileTaskService(repository, storage, "exports", 1, 1, Clock.systemUTC(),
                (name, tags) -> recordedMetrics.add(name + ":" + String.join(",", tags)), "node-1");
        RequestContext.setTenantId("tenant-a");
        RequestContext.setUserId("1001");
    }

    @AfterEach
    void tearDown() {
        fileTaskService.shutdown();
        RequestContext.clear();
    }

    @Test
    void exportShouldRunInBackgroundWithSubmitterContextAndStoreResult() throws Exception {
        FileTask submitted = fileTaskService.submitExport("order-export", "订单/../2026.csv", context -> {
            context.progress(50);
            String tenant = RequestContext.tenantId();
            context.output().write(("tenant=" + tenant).getBytes(StandardCharsets.UTF_8));
            context.message("导出 1 行");
        });

        FileTask finished = awaitFinished(submitted.taskId());

        assertThat(finished.status()).isEqualTo(FileTaskStatus.SUCCEEDED);
        assertThat(finished.progress()).isEqualTo(100);
        assertThat(finished.message()).isEqualTo("导出 1 行");
        assertThat(finished.fileName()).isEqualTo("订单/../2026.csv");
        assertThat(finished.instanceId()).isEqualTo("node-1");
        assertThat(finished.objectKey())
                .startsWith("file-tasks/tenant-a/")
                .endsWith("/" + submitted.taskId() + "/result.csv");
        assertThatThrownBy(() -> fileTaskService.downloadUrl(submitted.taskId(), Duration.ofMinutes(5)))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("openResult");
        try (InputStream result = fileTaskService.openResult(submitted.taskId())) {
            assertThat(new String(result.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("tenant=tenant-a");
        }
        awaitMetric("chaos.file.tasks:type,order-export,outcome,succeeded");
    }

    /**
     * 存储按任务 ID 读取时不带租户条件，由服务核对租户与提交人，结果文件同样不能跨租户读取。
     */
    @Test
    void taskShouldBeInvisibleToOtherTenantsAndUsers() throws Exception {
        String taskId = fileTaskService.submitExport("order-export", "a.csv",
                context -> context.output().write(1)).taskId();
        awaitFinished(taskId);

        for (String[] caller : new String[][] {{"tenant-b", "1001"}, {"tenant-a", "1002"}, {"", "1001"}}) {
            RequestContext.setTenantId(caller[0]);
            RequestContext.setUserId(caller[1]);
            assertThatThrownBy(() -> fileTaskService.find(taskId)).isInstanceOf(BizException.class);
            assertThatThrownBy(() -> fileTaskService.openResult(taskId)).isInstanceOf(BizException.class);
            assertThatThrownBy(() -> fileTaskService.downloadUrl(taskId, Duration.ofMinutes(5)))
                    .isInstanceOf(BizException.class);
            assertThat(fileTaskService.findMyTasks(null).records()).isEmpty();
        }
    }

    @Test
    void submitInsideTransactionShouldRunOnlyAfterCommit() throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        CountDownLatch started = new CountDownLatch(1);

        FileTask submitted = transaction.execute(status -> {
            FileTask task = fileTaskService.submitExport("order-export", "a.csv", context -> {
                started.countDown();
                context.output().write('x');
            });
            try {
                // 提交前后台线程不能开始执行（否则领取不到未提交的任务记录）
                assertThat(started.await(300, TimeUnit.MILLISECONDS)).isFalse();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return task;
        });

        assertThat(awaitFinished(submitted.taskId()).status()).isEqualTo(FileTaskStatus.SUCCEEDED);
    }

    @Test
    void submitInsideRolledBackTransactionShouldNeverRun() throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        CountDownLatch started = new CountDownLatch(1);

        FileTask submitted = transaction.execute(status -> {
            FileTask task = fileTaskService.submitImport("customer-import",
                    new ByteArrayInputStream("a,b".getBytes(StandardCharsets.UTF_8)), null,
                    context -> started.countDown());
            status.setRollbackOnly();
            return task;
        });

        assertThat(started.await(300, TimeUnit.MILLISECONDS)).isFalse();
        assertThat(repository.findById(submitted.taskId())).isEmpty();
        awaitMetric("chaos.file.tasks:type,customer-import,outcome,rolled_back");
    }

    @Test
    void importLargerThanLimitShouldBeRejectedWhileBuffering() {
        assertThatThrownBy(() -> fileTaskService.submitImport("customer-import",
                new ByteArrayInputStream(new byte[10_000]), null, context -> { }, 4_096))
                .isInstanceOf(BizException.class).hasMessageContaining("4096");
        assertThat(fileTaskService.findMyTasks(new PageQuery(1, 10)).records()).isEmpty();
    }

    @Test
    void importShouldReadUploadAndReportBusinessFailure() {
        FileTask submitted = fileTaskService.submitImport("customer-import",
                new ByteArrayInputStream("a,b".getBytes(StandardCharsets.UTF_8)), "错误报告.xlsx", context -> {
                    String content = new String(context.input().readAllBytes(), StandardCharsets.UTF_8);
                    throw new BizException(FileTaskErrorCode.FILE_TASK_RESULT_CONFLICT, "第 1 行格式错误：" + content);
                });

        FileTask finished = awaitFinished(submitted.taskId());

        assertThat(finished.status()).isEqualTo(FileTaskStatus.FAILED);
        assertThat(finished.message()).isEqualTo("第 1 行格式错误：a,b");
        assertThatThrownBy(() -> fileTaskService.openResult(submitted.taskId()))
                .isInstanceOf(BizException.class).hasMessageContaining("没有可下载的文件");
        awaitMetric("chaos.file.tasks:type,customer-import,outcome,failed");
    }

    @Test
    void unexpectedFailureShouldHideInternalMessage() {
        FileTask submitted = fileTaskService.submitExport("order-export", "a.csv", context -> {
            throw new IllegalStateException("connection refused: 10.0.0.8");
        });

        assertThat(awaitFinished(submitted.taskId()).message()).doesNotContain("10.0.0.8").contains("任务执行失败");
        awaitMetric("chaos.file.tasks:type,order-export,outcome,error");
    }

    /**
     * 无登录上下文提交的任务没有提交人：匿名调用方不能凭任务 ID 读取（两个空值不算同一个人），只能走内部方法。
     */
    @Test
    void anonymousCallerShouldNotAccessTaskSubmittedWithoutOwner() throws Exception {
        RequestContext.clear();
        FileTask submitted = fileTaskService.submitExport("nightly-export", "a.csv",
                context -> context.output().write(7));
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(
                () -> fileTaskService.findInternal(submitted.taskId()).status() == FileTaskStatus.SUCCEEDED);

        assertThatThrownBy(() -> fileTaskService.find(submitted.taskId())).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> fileTaskService.openResult(submitted.taskId())).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> fileTaskService.downloadUrl(submitted.taskId(), Duration.ofMinutes(5)))
                .isInstanceOf(BizException.class);
        RequestContext.setUserId("1001");
        assertThatThrownBy(() -> fileTaskService.find(submitted.taskId())).isInstanceOf(BizException.class);

        try (java.io.InputStream result = fileTaskService.openResultInternal(submitted.taskId())) {
            assertThat(result.readAllBytes()).containsExactly(7);
        }
        assertThatThrownBy(() -> fileTaskService.findInternal("missing")).isInstanceOf(BizException.class);
    }

    @Test
    void otherUsersShouldNotSeeTheTask() {
        FileTask submitted = fileTaskService.submitExport("order-export", "a.csv", context -> { });
        awaitFinished(submitted.taskId());

        RequestContext.setUserId("2002");

        assertThatThrownBy(() -> fileTaskService.find(submitted.taskId()))
                .isInstanceOf(BizException.class).hasMessageContaining("任务不存在");
    }

    @Test
    void shouldRejectWhenQueueIsFull() {
        CountDownLatch release = new CountDownLatch(1);
        FileTaskJob blocking = context -> release.await(5, TimeUnit.SECONDS);
        FileTask running = fileTaskService.submitExport("slow", "a.csv", blocking);
        await().pollInSameThread().atMost(Duration.ofSeconds(5))
                .until(() -> fileTaskService.find(running.taskId()).status() == FileTaskStatus.RUNNING);
        fileTaskService.submitExport("queued", "b.csv", blocking);
        assertThat(fileTaskService.activeTaskCount()).isEqualTo(1);
        assertThat(fileTaskService.queuedTaskCount()).isEqualTo(1);

        assertThatThrownBy(() -> fileTaskService.submitExport("rejected", "c.csv", blocking))
                .isInstanceOf(BizException.class).hasMessageContaining("排队任务较多");
        assertThat(recordedMetrics).contains("chaos.file.tasks:type,rejected,outcome,rejected");
        release.countDown();
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> {
                    assertThat(fileTaskService.activeTaskCount()).isZero();
                    assertThat(fileTaskService.queuedTaskCount()).isZero();
                });
    }

    /**
     * 排队期间已被超时扫描标为失败的任务（用户可能已经重新提交）轮到执行时必须放弃，否则同一批数据会导入两次。
     */
    @Test
    void taskFailedWhileQueuedShouldNotRunLater() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        FileTask running = fileTaskService.submitExport("slow", "a.csv", context -> release.await(5, TimeUnit.SECONDS));
        await().pollInSameThread().atMost(Duration.ofSeconds(5))
                .until(() -> fileTaskService.find(running.taskId()).status() == FileTaskStatus.RUNNING);
        CountDownLatch executed = new CountDownLatch(1);
        FileTask queued = fileTaskService.submitExport("queued", "b.csv", context -> executed.countDown());
        Thread.sleep(5);

        assertThat(fileTaskService.failInterrupted(Duration.ofHours(1), Duration.ZERO)).isEqualTo(1);
        release.countDown();

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(fileTaskService.activeTaskCount()).isZero();
            assertThat(fileTaskService.queuedTaskCount()).isZero();
        });
        assertThat(executed.await(200, TimeUnit.MILLISECONDS)).isFalse();
        assertThat(fileTaskService.find(queued.taskId()).status()).isEqualTo(FileTaskStatus.FAILED);
        awaitMetric("chaos.file.tasks:type,queued,outcome,skipped");
    }

    /**
     * 执行中被超时扫描判为中断的任务（用户可能已经重新提交）：结束时不能把 FAILED 改回 SUCCEEDED，结果文件也不保留。
     */
    @Test
    void taskFailedWhileRunningShouldKeepFailedStatus() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        FileTask running = fileTaskService.submitExport("slow", "a.csv", context -> {
            release.await(5, TimeUnit.SECONDS);
            context.output().write("late".getBytes(StandardCharsets.UTF_8));
        });
        await().pollInSameThread().atMost(Duration.ofSeconds(5))
                .until(() -> fileTaskService.find(running.taskId()).status() == FileTaskStatus.RUNNING);
        Thread.sleep(5);

        assertThat(fileTaskService.failInterrupted(Duration.ZERO, Duration.ofHours(1))).isEqualTo(1);
        release.countDown();

        await().atMost(Duration.ofSeconds(5)).until(() -> fileTaskService.activeTaskCount() == 0);
        FileTask finished = fileTaskService.find(running.taskId());
        assertThat(finished.status()).isEqualTo(FileTaskStatus.FAILED);
        assertThat(finished.objectKey()).isNull();
        assertThat(recordedMetrics).doesNotContain("chaos.file.tasks:type,slow,outcome,succeeded");
    }

    /**
     * 执行中被判为中断后，下一次上报进度应终止任务，避免与重新提交的任务并行处理同一批数据。
     */
    @Test
    void progressAfterTaskFailedShouldStopExecution() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch continued = new CountDownLatch(1);
        FileTask running = fileTaskService.submitExport("abandoned", "a.csv", context -> {
            release.await(5, TimeUnit.SECONDS);
            context.progress(60);
            continued.countDown();
        });
        await().pollInSameThread().atMost(Duration.ofSeconds(5))
                .until(() -> fileTaskService.find(running.taskId()).status() == FileTaskStatus.RUNNING);
        Thread.sleep(5);

        assertThat(fileTaskService.failInterrupted(Duration.ZERO, Duration.ofHours(1))).isEqualTo(1);
        release.countDown();

        awaitMetric("chaos.file.tasks:type,abandoned,outcome,abandoned");
        assertThat(continued.getCount()).isEqualTo(1);
        assertThat(fileTaskService.find(running.taskId()).status()).isEqualTo(FileTaskStatus.FAILED);
    }

    /**
     * 队列已满时应在缓冲上传文件之前拒绝，避免整份上传落盘后才发现无法排队。
     */
    @Test
    void importShouldBeRejectedBeforeBufferingUploadWhenQueueIsFull() {
        CountDownLatch release = new CountDownLatch(1);
        FileTaskJob blocking = context -> release.await(5, TimeUnit.SECONDS);
        FileTask running = fileTaskService.submitExport("slow", "a.csv", blocking);
        await().pollInSameThread().atMost(Duration.ofSeconds(5))
                .until(() -> fileTaskService.find(running.taskId()).status() == FileTaskStatus.RUNNING);
        fileTaskService.submitExport("queued", "b.csv", blocking);
        java.util.concurrent.atomic.AtomicBoolean read = new java.util.concurrent.atomic.AtomicBoolean();
        InputStream upload = new InputStream() {
            @Override
            public int read() {
                read.set(true);
                return -1;
            }
        };
        try {
            assertThatThrownBy(() -> fileTaskService.submitImport("rejected-import", upload, "r.xlsx", context -> { }))
                    .isInstanceOf(BizException.class).hasMessageContaining("排队任务较多");
            assertThat(read).as("队列已满时不应读取上传流").isFalse();
        } finally {
            release.countDown();
        }
    }

    /**
     * 复制上传流失败时必须删除已创建的临时文件。
     */
    @Test
    void importShouldDeleteTempFileWhenBufferingUploadFails() throws Exception {
        java.util.Set<Path> before = listInputTempFiles();
        InputStream failing = new InputStream() {
            private int count;

            @Override
            public int read() throws java.io.IOException {
                if (count++ > 10) {
                    throw new java.io.IOException("client aborted");
                }
                return 'x';
            }
        };

        assertThatThrownBy(() -> fileTaskService.submitImport("customer-import", failing, "r.xlsx", context -> { }))
                .isInstanceOf(java.io.UncheckedIOException.class);

        java.util.Set<Path> leaked = listInputTempFiles();
        leaked.removeAll(before);
        assertThat(leaked).isEmpty();
    }

    private static java.util.Set<Path> listInputTempFiles() throws java.io.IOException {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        try (var files = java.nio.file.Files.list(tmp)) {
            return files.filter(file -> file.getFileName().toString().startsWith("chaos-file-task-input-"))
                    .collect(java.util.stream.Collectors.toCollection(java.util.HashSet::new));
        }
    }

    @Test
    void rollingRestartSweepShouldProtectFreshPendingTasksAndPurgeExpiredObjects() throws Exception {
        Instant now = Instant.now();
        Instant fortyMinsAgo = now.minus(Duration.ofMinutes(40));
        Instant fiveMinsAgo = now.minus(Duration.ofMinutes(5));
        Instant tenDaysAgo = now.minus(Duration.ofDays(10));

        // 模拟另一健康节点刚入队 5 分钟的 PENDING 任务，以及崩溃节点 40 分钟未心跳的 RUNNING 任务
        repository.save(new FileTask("pending-peer", "export", "tenant-a", "1001",
                FileTaskStatus.PENDING, 0, "a.xlsx", null, null, "node-2", fiveMinsAgo, fiveMinsAgo));
        repository.save(new FileTask("running-stale", "export", "tenant-a", "1001",
                FileTaskStatus.RUNNING, 35, "b.xlsx", null, null, "node-dead", fortyMinsAgo, fortyMinsAgo));
        repository.save(new FileTask("running-same-node", "export", "tenant-a", "1001",
                FileTaskStatus.RUNNING, 10, "c.xlsx", null, null, "node-1", fiveMinsAgo, fiveMinsAgo));

        // RUNNING 30 分钟超时，PENDING 2 小时超时：不应误杀 pending-peer
        int swept = fileTaskService.failInterrupted(Duration.ofMinutes(30), Duration.ofHours(2));
        assertThat(swept).isEqualTo(1);
        assertThat(repository.findById("pending-peer").orElseThrow().status()).isEqualTo(FileTaskStatus.PENDING);
        assertThat(repository.findById("running-stale").orElseThrow().status()).isEqualTo(FileTaskStatus.FAILED);

        // 本节点实例重启定向回收只标记 node-1，不影响 node-2
        int instanceSwept = fileTaskService.failInterruptedForInstance("node-1");
        assertThat(instanceSwept).isEqualTo(1);
        assertThat(repository.findById("running-same-node").orElseThrow().status()).isEqualTo(FileTaskStatus.FAILED);
        assertThat(repository.findById("pending-peer").orElseThrow().status()).isEqualTo(FileTaskStatus.PENDING);

        // 分页查询提交人的任务
        PageResult<FileTask> myTasks = fileTaskService.findMyTasks(new PageQuery(1, 10));
        assertThat(myTasks.total()).isEqualTo(3);

        // 过期终态任务清理应同时删除对象存储文件与数据库记录
        String expiredKey = "file-tasks/tenant-a/2026/11/01/expired-1/result.csv";
        storage.put("exports", expiredKey, new ByteArrayInputStream("old".getBytes(StandardCharsets.UTF_8)), 3,
                "text/csv");
        repository.save(new FileTask("expired-1", "export", "tenant-a", "1001",
                FileTaskStatus.SUCCEEDED, 100, "old.csv", expiredKey, "done", "node-1", tenDaysAgo, tenDaysAgo));

        int purged = fileTaskService.purgeExpired(Duration.ofDays(7), 50);
        assertThat(purged).isEqualTo(1);
        assertThat(repository.findById("expired-1")).isEmpty();
        assertThatThrownBy(() -> storage.get("exports", expiredKey)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void excelHelperAndOpsEndpointShouldSupportExportAndImportWithErrorReport() throws Exception {
        ExcelFileTaskHelper helper = new ExcelFileTaskHelper(fileTaskService);

        // 1. 异步 Excel 导出
        FileTask exportTask = helper.submitExport("customer-export", "客户清单", CustomerRow.class,
                () -> List.of(new CustomerRow("C-1", "Alice"), new CustomerRow("C-2", "Bob")));
        FileTask finishedExport = awaitFinished(exportTask.taskId());
        assertThat(finishedExport.status()).isEqualTo(FileTaskStatus.SUCCEEDED);
        assertThat(finishedExport.fileName()).isEqualTo("客户清单.xlsx");
        assertThat(finishedExport.message()).contains("共 2 行");
        try (InputStream in = fileTaskService.openResult(exportTask.taskId());
                ExcelImports.StagedFile staged = ExcelImports.stage("out.xlsx", in, ExcelImports.Options.xlsx(1024 * 1024))) {
            List<CustomerRow> exportedRows = ExcelImports.read(staged, CustomerRow.class);
            assertThat(exportedRows).hasSize(2);
            assertThat(exportedRows.get(0).code).isEqualTo("C-1");
        }

        // 2. 异步 Excel 导入（含必填错误行，自动回传错误报告 XLSX）
        ExcelDocument uploadDoc = ExcelExports.write("upload.xlsx", CustomerRow.class,
                List.of(new CustomerRow("C-10", "Valid"), new CustomerRow("", "MissingCode")));
        List<CustomerRow> imported = new ArrayList<>();
        FileTask importTask = helper.submitSingleSheetImport(
                "customer-import",
                "客户导入.xlsx",
                new ByteArrayInputStream(uploadDoc.content()),
                "Sheet1",
                CustomerRow.class,
                1000,
                100,
                null,
                (row, rowNum) -> imported.add(row));
        FileTask finishedImport = awaitFinished(importTask.taskId());
        assertThat(finishedImport.status()).isEqualTo(FileTaskStatus.SUCCEEDED);
        assertThat(imported).hasSize(1);
        assertThat(finishedImport.objectKey()).isNotBlank();
        assertThat(finishedImport.message()).contains("成功 1 行").contains("失败 1 行");
        try (InputStream errorStream = fileTaskService.openResult(importTask.taskId())) {
            assertThat(errorStream.readAllBytes()).isNotEmpty();
        }

        // 3. 运维端点查询与动作验证
        FileTaskOpsEndpoint endpoint = new FileTaskOpsEndpoint(
                fileTaskService, Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofDays(7), 50);
        Map<String, Object> queryByOwner = endpoint.query(null, "tenant-a", "1001", 1, 10);
        assertThat((Long) queryByOwner.get("total")).isGreaterThanOrEqualTo(2L);
        Map<String, Object> queryByStatus = endpoint.query("succeeded", null, null, null, null);
        assertThat((Long) queryByStatus.get("total")).isGreaterThanOrEqualTo(2L);
        Map<String, Object> queryAll = endpoint.query(null, null, " ", 1, 20);
        assertThat((Long) queryAll.get("total")).isGreaterThanOrEqualTo(2L);
        Map<String, Object> sweepRes = endpoint.maintain(null, null);
        assertThat(sweepRes.get("action")).isEqualTo("sweep");
        Map<String, Object> purgeRes = endpoint.maintain("purge", 10);
        assertThat(purgeRes.get("action")).isEqualTo("purge");
        assertThatThrownBy(() -> endpoint.maintain("invalid", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inMemoryFileTaskRepositoryShouldCoverStaleInstanceSubmitterStatusAndRetentionOperations() {
        InMemoryFileTaskRepository mem = new InMemoryFileTaskRepository();
        Instant t0 = Instant.parse("2026-06-01T00:00:00Z");
        FileTask running = new FileTask("t-run", "export", "tenant-a", "u1", FileTaskStatus.RUNNING, 20,
                "a.xlsx", null, null, "node-1", t0, t0);
        FileTask pending = new FileTask("t-pen", "export", "tenant-a", "u1", FileTaskStatus.PENDING, 0,
                "b.xlsx", null, null, "node-2", t0.plusSeconds(10), t0.plusSeconds(10));
        FileTask done = new FileTask("t-done", "export", "", "u2", FileTaskStatus.SUCCEEDED, 100,
                "c.xlsx", "k1", "ok", "node-1", t0.minusSeconds(3600), t0.minusSeconds(1800));
        mem.save(running);
        mem.save(pending);
        mem.save(done);

        assertThat(mem.findById("t-run")).isPresent();
        assertThat(mem.failStale(t0.plusSeconds(5), t0.plusSeconds(1), "stale", t0.plusSeconds(20))).isEqualTo(1);
        assertThat(mem.findById("t-run").orElseThrow().status()).isEqualTo(FileTaskStatus.FAILED);

        assertThat(mem.failActiveByInstance("", "down", t0)).isZero();
        assertThat(mem.failActiveByInstance("node-2", "down", t0.plusSeconds(30))).isEqualTo(1);
        assertThat(mem.findById("t-pen").orElseThrow().status()).isEqualTo(FileTaskStatus.FAILED);

        assertThat(mem.findBySubmitter("tenant-a", "u1", null).total()).isEqualTo(2);
        assertThat(mem.findBySubmitter(null, "u2", new com.chaos.core.result.PageQuery(1, 10)).total()).isEqualTo(1);
        assertThat(mem.findByStatus(FileTaskStatus.FAILED, null).total()).isEqualTo(2);
        assertThat(mem.findByStatus(null, new com.chaos.core.result.PageQuery(1, 10)).total()).isEqualTo(3);

        assertThat(mem.findExpiredBefore(null, 10)).isEmpty();
        assertThat(mem.findExpiredBefore(t0, 0)).isEmpty();
        assertThat(mem.findExpiredBefore(t0.plusSeconds(60), 10)).hasSize(3);

        assertThat(mem.deleteById(null)).isZero();
        assertThat(mem.deleteById("t-done")).isEqualTo(1);
        assertThat(mem.deleteById("missing")).isZero();
    }

    public static class CustomerRow {
        @ExcelColumn(name = "客户编码", required = true)
        public String code;

        @ExcelColumn(name = "客户名称", required = true)
        public String name;

        public CustomerRow() {
        }

        public CustomerRow(String code, String name) {
            this.code = code;
            this.name = name;
        }
    }

    private void awaitMetric(String expected) {
        // 指标在最终状态写入之后记录，与任务线程存在先后，需要等待
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(recordedMetrics).contains(expected));
    }

    private FileTask awaitFinished(String taskId) {
        await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> {
            FileTaskStatus status = fileTaskService.find(taskId).status();
            return status == FileTaskStatus.SUCCEEDED || status == FileTaskStatus.FAILED;
        });
        return fileTaskService.find(taskId);
    }
}
