package com.chaos.autoconfigure.service;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Service 层配置属性。
 *
 * <p>该模块刻意不声明 Bean Validation 约束：service starter 不强制引入校验实现，
 * 仅有 jakarta.validation API 而没有实现时 {@code @Validated} 绑定会直接失败。
 * 数值下限在 {@code SpringRetryExecutor} 中兜底修正，嵌套对象在 setter 中恢复默认值。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.service")
public class ChaosServiceProperties {

    /**
     * 默认重试配置。
     */
    private Retry retry = new Retry();

    /**
     * 上下文传播配置。
     */
    private ContextPropagation contextPropagation = new ContextPropagation();

    /**
     * 异步文件任务（导入导出）配置。
     */
    private FileTask fileTask = new FileTask();

    /**
     * 通知渠道配置。
     */
    private Notify notify = new Notify();

    public Notify getNotify() {
        return notify;
    }

    public void setNotify(Notify notify) {
        this.notify = notify == null ? new Notify() : notify;
    }

    /**
     * 通知渠道配置。
     */
    public static class Notify {

        /**
         * 邮件发件人地址；SMTP 连接由 spring.mail.* 配置。
         */
        private String mailFrom;

        /**
         * Webhook 请求的连接与读取超时。
         */
        private Duration webhookTimeout = Duration.ofSeconds(5);

        /**
         * Webhook 端点：端点名 → 地址与签名密钥。发送时 recipients 填端点名。
         */
        private Map<String, WebhookEndpoint> webhookEndpoints = new LinkedHashMap<>();

        /**
         * 是否在存在 {@code PushRelay} Bean 时自动注册站内实时推送渠道（{@code push}）。
         */
        private boolean pushEnabled = true;

        /**
         * 是否开启通知发送失败自动重试。
         */
        private boolean retryEnabled = false;

        /**
         * 开启通知重试时的最大尝试次数（含首次发送）。
         */
        private int maxAttempts = 3;

        /**
         * 开启通知重试时的固定退避间隔（毫秒）。
         */
        private long backoffMs = 200;

        /**
         * 是否启用可靠发送（{@code NotificationService.sendReliably}）：通知随业务事务写入 outbox，提交后发送并重试。
         * 需要 chaos-mq 与 JDBC outbox 表。
         */
        private boolean outboxEnabled = false;

        /**
         * 异步发送（NotificationService.sendAsync）同时在发送的通知数上限，超出的进入等待队列。小于 1 时按 1 处理。
         */
        private int asyncMaxConcurrency = 64;

        /**
         * 异步发送等待队列的容量；并发与队列都满时新的异步发送被拒绝（返回的句柄以 NotificationRejectedException 异常完成）。
         * 0 表示不排队，负数按 0 处理。队列在内存中，进程退出即丢失，不能丢的通知使用可靠发送。
         */
        private int asyncQueueCapacity = 1024;

        public int getAsyncMaxConcurrency() {
            return asyncMaxConcurrency;
        }

        public void setAsyncMaxConcurrency(int asyncMaxConcurrency) {
            this.asyncMaxConcurrency = asyncMaxConcurrency;
        }

        public int getAsyncQueueCapacity() {
            return asyncQueueCapacity;
        }

        public void setAsyncQueueCapacity(int asyncQueueCapacity) {
            this.asyncQueueCapacity = asyncQueueCapacity;
        }

        public boolean isOutboxEnabled() {
            return outboxEnabled;
        }

        public void setOutboxEnabled(boolean outboxEnabled) {
            this.outboxEnabled = outboxEnabled;
        }

        public String getMailFrom() {
            return mailFrom;
        }

        public void setMailFrom(String mailFrom) {
            this.mailFrom = mailFrom;
        }

        public Duration getWebhookTimeout() {
            return webhookTimeout;
        }

        public void setWebhookTimeout(Duration webhookTimeout) {
            this.webhookTimeout = webhookTimeout;
        }

        public Map<String, WebhookEndpoint> getWebhookEndpoints() {
            return webhookEndpoints;
        }

        public void setWebhookEndpoints(Map<String, WebhookEndpoint> webhookEndpoints) {
            this.webhookEndpoints = webhookEndpoints == null ? new LinkedHashMap<>() : webhookEndpoints;
        }

        public boolean isPushEnabled() {
            return pushEnabled;
        }

        public void setPushEnabled(boolean pushEnabled) {
            this.pushEnabled = pushEnabled;
        }

        public boolean isRetryEnabled() {
            return retryEnabled;
        }

        public void setRetryEnabled(boolean retryEnabled) {
            this.retryEnabled = retryEnabled;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public long getBackoffMs() {
            return backoffMs;
        }

        public void setBackoffMs(long backoffMs) {
            this.backoffMs = backoffMs;
        }
    }

    /**
     * Webhook 端点。
     */
    public static class WebhookEndpoint {

        /**
         * 地址。
         */
        private URI url;

        /**
         * 签名密钥，接收方用它校验 X-Signature；通过环境变量注入。
         */
        private String secret;

        public URI getUrl() {
            return url;
        }

        public void setUrl(URI url) {
            this.url = url;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }
    }

    public FileTask getFileTask() {
        return fileTask;
    }

    public void setFileTask(FileTask fileTask) {
        this.fileTask = fileTask == null ? new FileTask() : fileTask;
    }

    /**
     * 异步文件任务配置。配置 bucket 且存在对象存储时启用。
     */
    public static class FileTask {

        /**
         * 结果文件存放的 bucket；不配置时不启用文件任务。
         */
        private String bucket;

        /**
         * 任务存储：memory（仅开发，重启丢失）或 jdbc（使用 chaos_file_task 表）。
         */
        private String store = "memory";

        /**
         * JDBC 存储的表名。
         */
        private String tableName = "chaos_file_task";

        /**
         * 同时执行的任务数。导出通常占用数据库连接与内存，按实例规格设置。
         */
        private int concurrency = 2;

        /**
         * 排队任务上限，超过后拒绝提交。
         */
        private int queueCapacity = 100;

        /**
         * 执行中（{@code RUNNING}）任务多久未更新视为已中断。
         */
        private Duration staleAfter = Duration.ofMinutes(30);

        /**
         * 排队中（{@code PENDING}）任务多久未开始执行视为排队超时中断；默认大于 {@code staleAfter}，
         * 避免多实例滚动重启时误杀其他健康节点刚入队的任务。
         */
        private Duration pendingStaleAfter = Duration.ofHours(2);

        /**
         * 当前服务节点的稳定实例标识（可选，例如 StatefulSet Pod 名）；配置后节点重启可立即回收自身遗留任务。
         */
        private String instanceId;

        /**
         * 终态任务（{@code SUCCEEDED} / {@code FAILED}）及其对象存储结果文件的保留时长。
         */
        private Duration retention = Duration.ofDays(7);

        /**
         * 后台周期回收僵死任务与清理过期文件任务的间隔；非正值时关闭周期调度。
         */
        private Duration cleanupInterval = Duration.ofMinutes(15);

        /**
         * 单轮清理过期文件任务的最大条数。
         */
        private int cleanupBatchSize = 100;

        /**
         * 基于 {@code ExcelFileTaskHelper} 的异步导入文件最大字节数（默认 20 MiB）。
         */
        private int maxImportBytes = 20 * 1024 * 1024;

        /**
         * 可选 Actuator 运维端点配置。
         */
        private OpsEndpoint opsEndpoint = new OpsEndpoint();

        public String getBucket() {
            return bucket;
        }

        public void setBucket(String bucket) {
            this.bucket = bucket;
        }

        public String getStore() {
            return store;
        }

        public void setStore(String store) {
            this.store = store;
        }

        public String getTableName() {
            return tableName;
        }

        public void setTableName(String tableName) {
            this.tableName = tableName;
        }

        public int getConcurrency() {
            return concurrency;
        }

        public void setConcurrency(int concurrency) {
            this.concurrency = concurrency;
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }

        public Duration getStaleAfter() {
            return staleAfter;
        }

        public void setStaleAfter(Duration staleAfter) {
            this.staleAfter = staleAfter == null ? Duration.ofMinutes(30) : staleAfter;
        }

        public Duration getPendingStaleAfter() {
            return pendingStaleAfter;
        }

        public void setPendingStaleAfter(Duration pendingStaleAfter) {
            this.pendingStaleAfter = pendingStaleAfter == null ? Duration.ofHours(2) : pendingStaleAfter;
        }

        public String getInstanceId() {
            return instanceId;
        }

        public void setInstanceId(String instanceId) {
            this.instanceId = instanceId;
        }

        public Duration getRetention() {
            return retention;
        }

        public void setRetention(Duration retention) {
            this.retention = retention == null ? Duration.ofDays(7) : retention;
        }

        public Duration getCleanupInterval() {
            return cleanupInterval;
        }

        public void setCleanupInterval(Duration cleanupInterval) {
            this.cleanupInterval = cleanupInterval;
        }

        public int getCleanupBatchSize() {
            return cleanupBatchSize;
        }

        public void setCleanupBatchSize(int cleanupBatchSize) {
            this.cleanupBatchSize = cleanupBatchSize;
        }

        public int getMaxImportBytes() {
            return maxImportBytes;
        }

        public void setMaxImportBytes(int maxImportBytes) {
            this.maxImportBytes = maxImportBytes;
        }

        public OpsEndpoint getOpsEndpoint() {
            return opsEndpoint;
        }

        public void setOpsEndpoint(OpsEndpoint opsEndpoint) {
            this.opsEndpoint = opsEndpoint == null ? new OpsEndpoint() : opsEndpoint;
        }
    }

    /**
     * 异步文件任务 Actuator 运维端点配置。
     */
    public static class OpsEndpoint {

        /**
         * 是否启用 {@code /actuator/chaosFileTasks} 运维端点，默认关闭。
         */
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public Retry getRetry() {
        return retry;
    }

    public void setRetry(Retry retry) {
        this.retry = retry == null ? new Retry() : retry;
    }

    public ContextPropagation getContextPropagation() {
        return contextPropagation;
    }

    public void setContextPropagation(ContextPropagation contextPropagation) {
        this.contextPropagation = contextPropagation == null ? new ContextPropagation() : contextPropagation;
    }

    /**
     * 默认 RetryExecutor 的重试配置。
     */
    public static class Retry {

        /**
         * 最大尝试次数（包含首次执行）。
         */
        private int maxAttempts = 3;

        /**
         * 固定退避间隔，单位毫秒。
         */
        private long backoffMs = 100;

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public long getBackoffMs() {
            return backoffMs;
        }

        public void setBackoffMs(long backoffMs) {
            this.backoffMs = backoffMs;
        }
    }

    /**
     * 上下文传播配置。
     */
    public static class ContextPropagation {

        /**
         * 是否把 chaos 上下文注册到 Micrometer Context Propagation（ContextRegistry）。
         *
         * <p>开启后 Reactor、CompletableFuture（配合 ContextExecutorService）等非 TaskExecutor 异步边界
         * 也能传播 trace、租户和用户上下文。默认关闭：chaos 恢复快照时会整体恢复 MDC，
         * 与 Micrometer Tracing 自带的 MDC 管理同时启用时需要先验证日志字段是否符合预期。</p>
         */
        private boolean micrometerEnabled = false;

        public boolean isMicrometerEnabled() {
            return micrometerEnabled;
        }

        public void setMicrometerEnabled(boolean micrometerEnabled) {
            this.micrometerEnabled = micrometerEnabled;
        }
    }
}
