package com.chaos.service.task;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContext;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.service.context.TraceContextTaskDecorator;
import com.chaos.storage.ObjectStorageClient;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 异步文件任务（大批量导入、导出）：请求线程提交后立即返回任务 ID，后台线程执行，结果文件上传到对象存储，
 * 用户轮询任务状态并下载结果。
 *
 * <p>提交时捕获当前租户、用户与 trace 上下文，在后台线程中恢复，业务代码照常使用租户隔离与数据权限。
 * 只有提交人可以查询和下载自己的任务。线程池有界，排队已满时拒绝提交（{@link FileTaskErrorCode#FILE_TASK_RATE_LIMITED}）。</p>
 *
 * <p>导入任务的上传文件在提交时先复制到临时文件：Servlet 的 multipart 临时文件在请求结束后会被删除。</p>
 *
 * <p>在事务内提交时，任务记录随调用方事务写入，后台执行推迟到事务提交之后；事务回滚则不执行并删除暂存的上传文件。
 * 否则后台线程可能在任务记录提交前就去领取它（PostgreSQL 下看不到未提交的行，任务永远停在排队中；
 * MySQL 下在行锁上等待，占住工作线程）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class FileTaskService {

    private static final Logger LOGGER = LoggerFactory.getLogger(FileTaskService.class);

    private static final Duration HEARTBEAT = Duration.ofMinutes(1);

    private static final String GENERIC_FAILURE = "任务执行失败，请稍后重试或联系管理员";

    private static final String INTERRUPTED_FAILURE = "服务重启导致任务中断，请重新提交";

    private static final DateTimeFormatter DATE_PATH = DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneOffset.UTC);

    private final FileTaskRepository repository;

    private final ObjectStorageClient storage;

    private final String bucket;

    private final Clock clock;

    private final ThreadPoolExecutor executor;

    private final ScheduledThreadPoolExecutor heartbeats;

    private final ChaosMetrics metrics;

    private final String instanceId;

    /**
     * 创建文件任务服务。
     *
     * @param repository 任务存储
     * @param storage 对象存储
     * @param bucket 结果文件所在 bucket
     * @param concurrency 同时执行的任务数
     * @param queueCapacity 排队任务上限
     * @param clock 时钟
     */
    public FileTaskService(FileTaskRepository repository, ObjectStorageClient storage, String bucket, int concurrency,
            int queueCapacity, Clock clock) {
        this(repository, storage, bucket, concurrency, queueCapacity, clock, null, null);
    }

    /**
     * 创建带指标的文件任务服务。
     *
     * @param repository 任务存储
     * @param storage 对象存储
     * @param bucket 结果文件所在 bucket
     * @param concurrency 同时执行的任务数
     * @param queueCapacity 排队任务上限
     * @param clock 时钟
     * @param metrics 治理指标，可为 {@code null}
     */
    public FileTaskService(FileTaskRepository repository, ObjectStorageClient storage, String bucket, int concurrency,
            int queueCapacity, Clock clock, ChaosMetrics metrics) {
        this(repository, storage, bucket, concurrency, queueCapacity, clock, metrics, null);
    }

    /**
     * 创建带指标和节点实例标识的文件任务服务。
     *
     * @param repository 任务存储
     * @param storage 对象存储
     * @param bucket 结果文件所在 bucket
     * @param concurrency 同时执行的任务数
     * @param queueCapacity 排队任务上限
     * @param clock 时钟
     * @param metrics 治理指标，可为 {@code null}
     * @param instanceId 当前服务实例标识；为空时自动生成进程内唯一标识
     */
    public FileTaskService(FileTaskRepository repository, ObjectStorageClient storage, String bucket, int concurrency,
            int queueCapacity, Clock clock, ChaosMetrics metrics, String instanceId) {
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
        this.bucket = Objects.requireNonNull(bucket, "bucket must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.instanceId = (instanceId == null || instanceId.isBlank())
                ? UUID.randomUUID().toString().replace("-", "")
                : instanceId.trim();
        AtomicInteger threadNumber = new AtomicInteger();
        int threads = Math.max(concurrency, 1);
        this.executor = new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(queueCapacity, 1)), runnable -> {
                    Thread thread = new Thread(runnable, "chaos-file-task-" + threadNumber.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        this.heartbeats = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "chaos-file-task-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        this.heartbeats.setRemoveOnCancelPolicy(true);
    }

    /**
     * 返回当前服务实例标识。
     *
     * @return 实例标识
     */
    public String instanceId() {
        return instanceId;
    }

    /**
     * 返回当前正在执行的异步文件任务数。
     *
     * @return 当前活跃执行的任务数
     */
    public int activeTaskCount() {
        return executor.getActiveCount();
    }

    /**
     * 返回当前在线程池队列中等待执行的异步文件任务数。
     *
     * @return 队列等待中的任务数
     */
    public int queuedTaskCount() {
        return executor.getQueue().size();
    }

    /**
     * 提交导出任务。
     *
     * @param taskType 业务类型，如 {@code order-export}
     * @param fileName 结果文件名，如 {@code 订单.xlsx}
     * @param job 写出结果文件的业务逻辑
     * @return 已提交的任务
     */
    public FileTask submitExport(String taskType, String fileName, FileTaskJob job) {
        return submit(taskType, fileName, null, job);
    }

    /**
     * 提交导入任务。上传文件在本方法内复制到临时文件，调用方可以在返回后关闭 {@code upload}。
     *
     * @param taskType 业务类型，如 {@code customer-import}
     * @param upload 上传文件内容
     * @param resultFileName 错误报告等结果文件名；任务不写结果时不会产生文件
     * @param job 导入逻辑
     * @return 已提交的任务
     */
    public FileTask submitImport(String taskType, InputStream upload, String resultFileName, FileTaskJob job) {
        return submitImport(taskType, upload, resultFileName, job, Long.MAX_VALUE);
    }

    /**
     * 提交导入任务，并限制上传文件大小：复制到临时文件时超过 {@code maxInputBytes} 立即停止并拒绝，
     * 不会先把超大上传整份落盘。
     *
     * @param taskType 业务类型，如 {@code customer-import}
     * @param upload 上传文件内容
     * @param resultFileName 错误报告等结果文件名；任务不写结果时不会产生文件
     * @param job 导入逻辑
     * @param maxInputBytes 上传文件大小上限（字节），必须为正数
     * @return 已提交的任务
     * @throws BizException 上传文件超过上限（{@link CommonErrorCode#BAD_REQUEST}）
     */
    public FileTask submitImport(String taskType, InputStream upload, String resultFileName, FileTaskJob job,
            long maxInputBytes) {
        if (maxInputBytes <= 0) {
            throw new IllegalArgumentException("maxInputBytes must be greater than 0");
        }
        Objects.requireNonNull(upload, "upload must not be null");
        Objects.requireNonNull(job, "job must not be null");
        // 先粗略检查排队容量，避免整份上传落盘后才因队列已满被拒绝；最终以线程池提交结果为准。
        if (executor.isShutdown() || executor.getQueue().remainingCapacity() == 0) {
            record(taskType, "rejected");
            throw new BizException(FileTaskErrorCode.FILE_TASK_RATE_LIMITED);
        }
        Path inputFile = null;
        boolean submitted = false;
        try {
            inputFile = Files.createTempFile("chaos-file-task-input-", ".tmp");
            try (OutputStream output = Files.newOutputStream(inputFile)) {
                copyLimited(upload, output, maxInputBytes);
            }
            FileTask task = submit(taskType, resultFileName, inputFile, job);
            submitted = true;
            return task;
        } catch (IOException ex) {
            throw new UncheckedIOException("failed to buffer uploaded file for import task", ex);
        } finally {
            if (!submitted) {
                deleteQuietly(inputFile);
            }
        }
    }

    /**
     * 查询当前用户的任务。
     *
     * <p>没有提交人的任务（定时任务等无登录上下文时提交）不属于任何用户：当前请求同样没有登录用户时不能把两个空值
     * 当作同一个人，否则任何拿到任务 ID 的匿名调用方都能读取。这类任务只能通过 {@link #findInternal(String)} 访问。</p>
     *
     * @param taskId 任务 ID
     * @return 任务
     * @throws BizException 任务不存在或不属于当前用户（{@link FileTaskErrorCode#FILE_TASK_NOT_FOUND}）
     */
    public FileTask find(String taskId) {
        return repository.findById(taskId)
                .filter(FileTaskService::ownedByCurrentUser)
                .orElseThrow(() -> new BizException(FileTaskErrorCode.FILE_TASK_NOT_FOUND));
    }

    /**
     * 不做归属校验地查询任务，只供内部调用（定时任务、运维流程、已自行鉴权的后台逻辑）。
     *
     * <p>不要把它直接暴露给以任务 ID 为入参的对外接口。</p>
     *
     * @param taskId 任务 ID
     * @return 任务
     * @throws BizException 任务不存在（{@link FileTaskErrorCode#FILE_TASK_NOT_FOUND}）
     * @since 4.4.0
     */
    public FileTask findInternal(String taskId) {
        return repository.findById(taskId)
                .orElseThrow(() -> new BizException(FileTaskErrorCode.FILE_TASK_NOT_FOUND));
    }

    /**
     * 不做归属校验地打开结果文件，只供内部调用；约束同 {@link #findInternal(String)}。
     *
     * @param taskId 任务 ID
     * @return 结果文件内容，调用方负责关闭
     * @throws BizException 任务不存在，或尚未成功产出结果
     * @since 4.4.0
     */
    public InputStream openResultInternal(String taskId) {
        FileTask task = findInternal(taskId);
        if (task.status() != FileTaskStatus.SUCCEEDED || task.objectKey() == null) {
            throw new BizException(FileTaskErrorCode.FILE_TASK_RESULT_CONFLICT);
        }
        return storage.get(bucket, task.objectKey());
    }

    private static boolean ownedByCurrentUser(FileTask task) {
        String ownerId = task.ownerId();
        if (ownerId == null || ownerId.isBlank()) {
            return false;
        }
        return ownerId.equals(RequestContext.userId())
                && Objects.equals(blankToEmpty(task.tenantId()), blankToEmpty(RequestContext.tenantId()));
    }

    private static String blankToEmpty(String value) {
        return value == null || value.isBlank() ? "" : value;
    }

    /**
     * 分页查询当前登录用户的异步文件任务列表。
     *
     * @param page 分页参数
     * @return 分页结果
     */
    public PageResult<FileTask> findMyTasks(PageQuery page) {
        return findBySubmitter(RequestContext.tenantId(), RequestContext.userId(), page);
    }

    /**
     * 按提交人租户与用户 ID 分页查询异步文件任务列表。
     *
     * @param tenantId 租户标识
     * @param userId 提交人用户 ID
     * @param page 分页参数
     * @return 分页结果
     */
    public PageResult<FileTask> findBySubmitter(String tenantId, String userId, PageQuery page) {
        return repository.findBySubmitter(tenantId, userId, page == null ? new PageQuery(1, 20) : page);
    }

    /**
     * 按任务状态分页查询（供运维排查使用）。
     *
     * @param status 任务状态，为 {@code null} 时查询全部状态
     * @param page 分页参数
     * @return 分页结果
     */
    public PageResult<FileTask> findByStatus(FileTaskStatus status, PageQuery page) {
        return repository.findByStatus(status, page == null ? new PageQuery(1, 20) : page);
    }

    /**
     * 生成结果文件的临时下载地址。
     *
     * <p>若底层对象存储（如 {@code LocalObjectStorageClient}）不支持预签名 URL，则抛出带明确修复指引的
     * {@link ChaosDiagnosticException}，引导调用方改用 {@link #openResult(String)} 流式响应或切换为 MinIO / OSS。</p>
     *
     * @param taskId 任务 ID
     * @param ttl 地址有效期
     * @return 下载地址
     */
    public URL downloadUrl(String taskId, Duration ttl) {
        FileTask task = resultTask(taskId);
        try {
            return storage.presignedGetUrl(bucket, task.objectKey(), ttl);
        } catch (UnsupportedOperationException ex) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "当前对象存储不支持生成预签名下载 URL（taskId=" + taskId + "）",
                    "当前配置的 ObjectStorageClient（" + storage.getClass().getSimpleName()
                            + "）不支持直链签名（例如本地卷存储 LocalObjectStorageClient）",
                    "在应用受保护的下载接口中改用 FileTaskService#openResult(taskId) 流式传输结果文件，"
                            + "或将 chaos.storage.provider 切换为 minio / oss"), ex);
        }
    }

    /**
     * 打开结果文件，适合由应用自己的接口转发下载（对象存储不对外暴露时）。
     *
     * @param taskId 任务 ID
     * @return 结果文件内容，调用方负责关闭
     */
    public InputStream openResult(String taskId) {
        FileTask task = resultTask(taskId);
        return storage.get(bucket, task.objectKey());
    }

    /**
     * 把长时间未更新的任务标记为失败。
     *
     * @param staleAfter 多久未更新视为已中断
     * @return 标记的任务数
     */
    public int failInterrupted(Duration staleAfter) {
        return failInterrupted(staleAfter, staleAfter);
    }

    /**
     * 按执行中与排队中不同阈值把长时间未更新的任务标记为失败，防止多实例滚动重启误杀其他节点刚入队的 {@link FileTaskStatus#PENDING} 任务。
     *
     * @param runningStaleAfter {@link FileTaskStatus#RUNNING} 多久未更新视为已中断
     * @param pendingStaleAfter {@link FileTaskStatus#PENDING} 多久未开始执行视为排队超时中断
     * @return 标记的任务数
     */
    public int failInterrupted(Duration runningStaleAfter, Duration pendingStaleAfter) {
        Objects.requireNonNull(runningStaleAfter, "runningStaleAfter must not be null");
        Objects.requireNonNull(pendingStaleAfter, "pendingStaleAfter must not be null");
        Instant now = clock.instant();
        return repository.failStale(
                now.minus(runningStaleAfter),
                now.minus(pendingStaleAfter),
                INTERRUPTED_FAILURE,
                now);
    }

    /**
     * 将指定实例名下遗留的未完成任务立即标记为失败（适合配置了稳定节点 {@code instance-id} 的原地重启场景）。
     *
     * @param targetInstanceId 实例标识
     * @return 标记的任务数
     */
    public int failInterruptedForInstance(String targetInstanceId) {
        if (targetInstanceId == null || targetInstanceId.isBlank()) {
            return 0;
        }
        return repository.failActiveByInstance(targetInstanceId.trim(), INTERRUPTED_FAILURE, clock.instant());
    }

    /**
     * 清理超过保留期的终态任务及其关联的对象存储结果文件。
     *
     * @param retention 终态任务保留时长
     * @param limit 单次最大清理条数
     * @return 实际清理的任务条数
     */
    public int purgeExpired(Duration retention, int limit) {
        Objects.requireNonNull(retention, "retention must not be null");
        if (limit <= 0) {
            return 0;
        }
        Instant cutoff = clock.instant().minus(retention);
        List<FileTask> expired = repository.findExpiredBefore(cutoff, limit);
        int purged = 0;
        for (FileTask task : expired) {
            if (task.objectKey() != null && !task.objectKey().isBlank()) {
                try {
                    storage.delete(bucket, task.objectKey());
                } catch (RuntimeException ex) {
                    LOGGER.warn("Failed to delete expired file task object {}/{} for task {}, skipping row purge",
                            bucket, task.objectKey(), task.taskId(), ex);
                    continue;
                }
            }
            purged += repository.deleteById(task.taskId());
        }
        return purged;
    }

    /**
     * 停止接收新任务并等待执行中的任务结束（最多 30 秒）。
     */
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            heartbeats.shutdownNow();
        }
    }

    private FileTask submit(String taskType, String fileName, Path inputFile, FileTaskJob job) {
        Objects.requireNonNull(job, "job must not be null");
        Instant now = clock.instant();
        FileTask task = new FileTask(UUID.randomUUID().toString().replace("-", ""), taskType, RequestContext.tenantId(),
                RequestContext.userId(), FileTaskStatus.PENDING, 0, fileName, null, null, instanceId, now, now);
        repository.save(task);
        Runnable work = new TraceContextTaskDecorator().decorate(() -> run(task, inputFile, job));
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            // 任务记录随调用方事务提交后才对后台线程可见；用 afterCompletion 而不是 afterCommit，
            // 在其他同步回调的提交后阶段登记时也能触发。
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) {
                        dispatchAfterCommit(task, inputFile, work);
                    } else {
                        deleteQuietly(inputFile);
                        record(taskType, "rolled_back");
                    }
                }
            });
            return task;
        }
        try {
            executor.execute(work);
        } catch (RejectedExecutionException ex) {
            markRejected(task, inputFile);
            throw new BizException(FileTaskErrorCode.FILE_TASK_RATE_LIMITED);
        }
        return task;
    }

    /**
     * 事务提交后派发：调用方已经拿到任务 ID，排队已满时不能再抛给调用方，只能把任务标记为失败。
     */
    private void dispatchAfterCommit(FileTask task, Path inputFile, Runnable work) {
        try {
            executor.execute(work);
        } catch (RejectedExecutionException ex) {
            LOGGER.warn("File task {} ({}) rejected after commit because the queue is full",
                    task.taskId(), task.taskType());
            // afterCompletion 阶段原事务已结束但连接仍绑在当前线程：在这里直接写库会落在已结束的事务连接上，
            // 是否提交取决于事务管理器（JPA 或连接池归还时回滚会丢失）。改到没有绑定事务资源的后台线程上写，
            // 写入使用独立连接、独立提交，效果等同 REQUIRES_NEW。
            Runnable markFailed = () -> {
                try {
                    markRejected(task, inputFile);
                } catch (RuntimeException saveFailure) {
                    LOGGER.warn("Failed to mark rejected file task {} as failed", task.taskId(), saveFailure);
                }
            };
            try {
                heartbeats.execute(markFailed);
            } catch (RejectedExecutionException shutdown) {
                markFailed.run();
            }
        }
    }

    private void markRejected(FileTask task, Path inputFile) {
        deleteQuietly(inputFile);
        record(task.taskType(), "rejected");
        repository.save(task.with(FileTaskStatus.FAILED, 0, FileTaskErrorCode.FILE_TASK_RATE_LIMITED.message(),
                clock.instant()));
    }

    private static void copyLimited(InputStream input, OutputStream output, long maxBytes) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new BizException(CommonErrorCode.BAD_REQUEST, "上传文件超过大小上限 " + maxBytes + " 字节");
            }
            output.write(buffer, 0, read);
        }
    }

    private void record(String taskType, String outcome) {
        metrics.increment(ChaosMeterNames.FILE_TASKS, "type", taskType, ChaosMeterNames.TAG_OUTCOME, outcome);
    }

    private void run(FileTask submitted, Path inputFile, FileTaskJob job) {
        Path outputFile = null;
        ExecutionContext context = new ExecutionContext(submitted.with(FileTaskStatus.RUNNING, 0, null, clock.instant()),
                inputFile);
        boolean claimed;
        try {
            claimed = repository.saveIfStatus(context.task, FileTaskStatus.PENDING);
        } catch (RuntimeException ex) {
            // 领取失败（数据库不可用等）：任务保持排队状态，由超时扫描判为失败；暂存的上传文件必须删除。
            LOGGER.error("Failed to start file task {} ({})", submitted.taskId(), submitted.taskType(), ex);
            deleteQuietly(inputFile);
            record(submitted.taskType(), "error");
            return;
        }
        if (!claimed) {
            // 排队期间已被超时扫描标记为失败（用户可能已经重新提交），或已被删除：不能再执行，否则会重复导入。
            LOGGER.warn("File task {} ({}) is no longer pending, skipping execution",
                    submitted.taskId(), submitted.taskType());
            deleteQuietly(inputFile);
            record(submitted.taskType(), "skipped");
            return;
        }
        // 后台心跳：业务代码长时间不调用 progress() 时也刷新最近更新时间，避免执行中的任务被超时扫描判为中断。
        ScheduledFuture<?> heartbeat = scheduleHeartbeat(context);
        try {
            outputFile = Files.createTempFile("chaos-file-task-output-", ".tmp");
            try (OutputStream output = Files.newOutputStream(outputFile)) {
                context.output = output;
                job.run(context);
            } finally {
                context.closeInput();
            }
            long size = Files.size(outputFile);
            String objectKey = null;
            if (size > 0 && submitted.fileName() != null) {
                // 文件名只作为展示名保存在任务里，不放进对象 key；加入安全清洗后的租户目录前缀实现对象存储物理路径隔离。
                objectKey = "file-tasks/" + sanitizeTenantSegment(submitted.tenantId()) + "/"
                        + DATE_PATH.format(submitted.createdAt()) + "/" + submitted.taskId()
                        + "/result" + extension(submitted.fileName());
                try (InputStream result = Files.newInputStream(outputFile)) {
                    storage.put(bucket, objectKey, result, size, contentType(submitted.fileName()));
                }
            }
            String resultName = objectKey == null ? null : submitted.fileName();
            String resultKey = objectKey;
            if (context.finish(task -> task.succeeded(resultName, resultKey, context.message, clock.instant()))) {
                record(submitted.taskType(), "succeeded");
            } else {
                deleteResultQuietly(objectKey);
                record(submitted.taskType(), "abandoned");
            }
        } catch (TaskAbandonedException ex) {
            LOGGER.warn("File task {} ({}) was marked failed or removed while running, stopping execution",
                    submitted.taskId(), submitted.taskType());
            record(submitted.taskType(), "abandoned");
        } catch (BizException ex) {
            if (context.finish(task -> task.with(FileTaskStatus.FAILED, task.progress(), ex.getMessage(),
                    clock.instant()))) {
                record(submitted.taskType(), "failed");
            } else {
                record(submitted.taskType(), "abandoned");
            }
        } catch (Exception ex) {
            record(submitted.taskType(), "error");
            LOGGER.error("File task {} ({}) failed", submitted.taskId(), submitted.taskType(), ex);
            context.finish(task -> task.with(FileTaskStatus.FAILED, task.progress(), GENERIC_FAILURE,
                    clock.instant()));
        } finally {
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            deleteQuietly(inputFile);
            deleteQuietly(outputFile);
        }
    }

    private ScheduledFuture<?> scheduleHeartbeat(ExecutionContext context) {
        try {
            long period = HEARTBEAT.toMillis();
            return heartbeats.scheduleAtFixedRate(context::heartbeat, period, period, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            LOGGER.warn("File task heartbeat scheduler is shut down, task {} runs without heartbeat",
                    context.taskId());
            return null;
        }
    }

    private void deleteResultQuietly(String objectKey) {
        if (objectKey == null) {
            return;
        }
        try {
            storage.delete(bucket, objectKey);
        } catch (RuntimeException ex) {
            LOGGER.warn("Failed to delete orphan file task result {}/{}", bucket, objectKey, ex);
        }
    }

    private FileTask resultTask(String taskId) {
        FileTask task = find(taskId);
        if (task.status() != FileTaskStatus.SUCCEEDED || task.objectKey() == null) {
            throw new BizException(FileTaskErrorCode.FILE_TASK_RESULT_CONFLICT);
        }
        return task;
    }

    static String sanitizeTenantSegment(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return "global";
        }
        String sanitized = tenantId.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        if (sanitized.isEmpty() || ".".equals(sanitized) || "..".equals(sanitized)) {
            return "global";
        }
        return sanitized;
    }

    private static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String extension = dot < 0 ? "" : fileName.substring(dot + 1);
        return extension.matches("[A-Za-z0-9]{1,10}") ? "." + extension.toLowerCase(Locale.ROOT) : "";
    }

    private static String contentType(String fileName) {
        if (fileName.endsWith(".xlsx")) {
            return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        }
        String guessed = URLConnection.guessContentTypeFromName(fileName);
        return guessed == null ? "application/octet-stream" : guessed;
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ex) {
            LOGGER.warn("Failed to delete file task temp file {}", file, ex);
        }
    }

    /**
     * 任务在执行期间已被超时扫描标记为失败或被删除：继续执行会与用户重新提交的任务重复处理数据。
     */
    private static final class TaskAbandonedException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        TaskAbandonedException(String taskId) {
            super("file task " + taskId + " is no longer running", null, false, false);
        }
    }

    /**
     * 单次执行的上下文。由任务线程使用；{@link #heartbeat()} 在心跳线程执行，任务状态读写按对象加锁。
     * 所有状态写入都要求库内仍是 {@link FileTaskStatus#RUNNING}，不会把超时扫描已经判定的失败改回成功。
     */
    private final class ExecutionContext implements FileTaskContext {

        private FileTask task;

        private boolean abandoned;

        private final Path inputFile;

        private InputStream input;

        private OutputStream output;

        private String message;

        ExecutionContext(FileTask task, Path inputFile) {
            this.task = task;
            this.inputFile = inputFile;
        }

        @Override
        public String taskId() {
            return task.taskId();
        }

        @Override
        public InputStream input() {
            if (inputFile == null) {
                throw new IllegalStateException("export task has no input file");
            }
            if (input == null) {
                try {
                    input = Files.newInputStream(inputFile);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
            return input;
        }

        @Override
        public OutputStream output() {
            return output;
        }

        @Override
        public synchronized void progress(int percent) {
            if (abandoned) {
                throw new TaskAbandonedException(task.taskId());
            }
            int bounded = Math.max(0, Math.min(99, percent));
            Instant now = clock.instant();
            // 进度变化或距上次保存超过 1 分钟时保存：后者刷新最近更新时间，避免长任务被判为中断。
            if (bounded != task.progress() || task.updatedAt().plus(HEARTBEAT).isBefore(now)) {
                saveRunning(task.with(FileTaskStatus.RUNNING, bounded, task.message(), now));
                if (abandoned) {
                    throw new TaskAbandonedException(task.taskId());
                }
            }
        }

        synchronized void heartbeat() {
            if (abandoned) {
                return;
            }
            try {
                saveRunning(task.with(FileTaskStatus.RUNNING, task.progress(), task.message(), clock.instant()));
            } catch (RuntimeException ex) {
                LOGGER.warn("Failed to refresh heartbeat of file task {}", task.taskId(), ex);
            }
        }

        /**
         * 写入终态；任务已不是执行中时放弃写入并返回 {@code false}。
         */
        synchronized boolean finish(UnaryOperator<FileTask> terminal) {
            if (abandoned) {
                return false;
            }
            FileTask finished = terminal.apply(task);
            if (!repository.saveIfStatus(finished, FileTaskStatus.RUNNING)) {
                abandoned = true;
                LOGGER.warn("File task {} ({}) is no longer running, discarding its {} result",
                        task.taskId(), task.taskType(), finished.status());
                return false;
            }
            task = finished;
            return true;
        }

        private void saveRunning(FileTask running) {
            if (repository.saveIfStatus(running, FileTaskStatus.RUNNING)) {
                task = running;
            } else {
                abandoned = true;
            }
        }

        @Override
        public void message(String message) {
            this.message = message;
        }

        void closeInput() throws IOException {
            if (input != null) {
                input.close();
            }
        }
    }
}
