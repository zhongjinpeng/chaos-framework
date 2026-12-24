package com.chaos.autoconfigure.process;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 流程引擎自动装配配置。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.process")
public class ChaosProcessProperties {

    /**
     * 流程存储：memory（默认，仅开发和测试）、jdbc（生产）或 none（不注册引擎，由应用提供 ProcessEngine）。
     */
    private EngineType engine = EngineType.MEMORY;

    /**
     * JDBC 存储的表名前缀。
     */
    private String tablePrefix = "chaos_process_";

    /**
     * 严格限制办理人写入的流程变量：为 {@code true} 时，没有声明 {@code ProcessNode#withWritableVariables} 的用户任务
     * 节点不允许在办理时写入任何流程变量。默认 {@code false}（未声明时不限制，兼容旧定义）。
     */
    private boolean strictVariableWrites = false;

    /**
     * 任务超时扫描配置。
     */
    @Valid
    @NotNull(message = "chaos.process.overdue must not be null")
    private Overdue overdue = new Overdue();

    /**
     * Saga 协调器配置。
     */
    @Valid
    @NotNull(message = "chaos.process.saga must not be null")
    private Saga saga = new Saga();

    /**
     * 流程引擎与 Saga 运维 Actuator 端点配置。
     */
    @Valid
    @NotNull(message = "chaos.process.ops-endpoint must not be null")
    private OpsEndpoint opsEndpoint = new OpsEndpoint();

    /**
     * 已结束流程实例与终态 Saga 记录的定期清理（默认关闭）。
     */
    @Valid
    @NotNull(message = "chaos.process.retention must not be null")
    private Retention retention = new Retention();

    public boolean isStrictVariableWrites() {
        return strictVariableWrites;
    }

    public void setStrictVariableWrites(boolean strictVariableWrites) {
        this.strictVariableWrites = strictVariableWrites;
    }

    public String getTablePrefix() {
        return tablePrefix;
    }

    public void setTablePrefix(String tablePrefix) {
        this.tablePrefix = tablePrefix;
    }

    public Overdue getOverdue() {
        return overdue;
    }

    public void setOverdue(Overdue overdue) {
        this.overdue = overdue == null ? new Overdue() : overdue;
    }

    /**
     * 任务超时扫描配置。节点设置了办理时限（dueIn）时，超时后发出 ProcessTaskOverdueEvent。
     */
    public static class Overdue {

        /**
         * 是否运行超时扫描。
         */
        private boolean enabled = true;

        /**
         * 扫描间隔，决定超时事件最晚延迟多久发出。
         */
        @NotNull(message = "chaos.process.overdue.interval must not be null")
        private Duration interval = Duration.ofMinutes(1);

        /**
         * 每轮最多处理的任务数。
         */
        @Min(value = 1, message = "chaos.process.overdue.batch-size must be positive")
        private int batchSize = 200;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getInterval() {
            return interval;
        }

        public void setInterval(Duration interval) {
            this.interval = interval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }

    public EngineType getEngine() {
        return engine;
    }

    public void setEngine(EngineType engine) {
        this.engine = engine == null ? EngineType.NONE : engine;
    }

    public Saga getSaga() {
        return saga;
    }

    public void setSaga(Saga saga) {
        this.saga = saga == null ? new Saga() : saga;
    }

    public OpsEndpoint getOpsEndpoint() {
        return opsEndpoint;
    }

    public void setOpsEndpoint(OpsEndpoint opsEndpoint) {
        this.opsEndpoint = opsEndpoint == null ? new OpsEndpoint() : opsEndpoint;
    }

    public Retention getRetention() {
        return retention;
    }

    public void setRetention(Retention retention) {
        this.retention = retention == null ? new Retention() : retention;
    }

    /**
     * 历史数据清理配置：开启后定期删除结束时间早于保留期的流程实例（连同任务、候选人、流转历史与幂等请求），
     * 以及更新时间早于保留期的 {@code COMPLETED} / {@code COMPENSATED} Saga 记录。
     */
    public static class Retention {

        /**
         * 是否开启定期清理；默认关闭，历史数据只能通过运维端点手工归档。
         */
        private boolean enabled = false;

        /**
         * 保留期：结束（Saga 为最后更新）早于该时长的记录会被删除。
         */
        @NotNull(message = "chaos.process.retention.keep must not be null")
        private Duration keep = Duration.ofDays(180);

        /**
         * 两轮清理之间的间隔。
         */
        @NotNull(message = "chaos.process.retention.interval must not be null")
        private Duration interval = Duration.ofHours(1);

        /**
         * 单批删除的流程实例数与 Saga 记录数（分别计算）；每轮按批循环，直到清完或用完时间预算（间隔的一半，最多 5 分钟）。
         */
        @Min(value = 1, message = "chaos.process.retention.batch-size must be positive")
        private int batchSize = 500;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getKeep() {
            return keep;
        }

        public void setKeep(Duration keep) {
            this.keep = keep;
        }

        public Duration getInterval() {
            return interval;
        }

        public void setInterval(Duration interval) {
            this.interval = interval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }

    /**
     * 流程引擎与 Saga 运维 Actuator 端点配置。
     */
    public static class OpsEndpoint {

        /**
         * 是否启用 {@code chaosProcessOps} Actuator 运维端点（默认关闭）。
         */
        private boolean enabled = false;

        /**
         * 运维端点清理终态 Saga 与流程历史时允许的最小保留期，请求的保留期小于该值时返回 400，避免一次调用删除全部记录。
         */
        @NotNull(message = "chaos.process.ops-endpoint.min-retention must not be null")
        private Duration minRetention = Duration.ofDays(1);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getMinRetention() {
            return minRetention;
        }

        public void setMinRetention(Duration minRetention) {
            this.minRetention = minRetention;
        }
    }

    /**
     * Saga 协调器配置。
     */
    public static class Saga {

        /**
         * Saga 状态存储。none 不持久化，进程在两步之间崩溃时不会补偿；jdbc 使用 chaos_saga_instance 表并启用崩溃恢复。
         */
        private SagaStore store = SagaStore.NONE;

        /**
         * JDBC 存储的表名。
         */
        private String tableName = "chaos_saga_instance";

        /**
         * 实例多久未更新视为执行进程已崩溃并由恢复任务接管。必须大于单步最长耗时，否则仍在执行的实例会被误接管。
         */
        @NotNull(message = "chaos.process.saga.stale-after must not be null")
        private Duration staleAfter = Duration.ofMinutes(5);

        /**
         * 补偿失败后恢复任务的最大重试次数，超过后需要人工处理。
         */
        @Min(value = 1, message = "chaos.process.saga.max-attempts must be positive")
        private int maxAttempts = 5;

        /**
         * 每轮恢复最多处理的实例数。
         */
        @Min(value = 1, message = "chaos.process.saga.batch-size must be positive")
        private int batchSize = 50;

        /**
         * 是否运行定时恢复任务；关闭后可自行调用 SagaCoordinator#recover。
         */
        private boolean recoveryEnabled = true;

        /**
         * 启动后首次恢复的延迟。
         */
        @NotNull(message = "chaos.process.saga.recovery-initial-delay must not be null")
        private Duration recoveryInitialDelay = Duration.ofSeconds(30);

        /**
         * 两轮恢复的间隔。
         */
        @NotNull(message = "chaos.process.saga.recovery-interval must not be null")
        private Duration recoveryInterval = Duration.ofSeconds(30);

        public SagaStore getStore() {
            return store;
        }

        public void setStore(SagaStore store) {
            this.store = store == null ? SagaStore.NONE : store;
        }

        public String getTableName() {
            return tableName;
        }

        public void setTableName(String tableName) {
            this.tableName = tableName;
        }

        public Duration getStaleAfter() {
            return staleAfter;
        }

        public void setStaleAfter(Duration staleAfter) {
            this.staleAfter = staleAfter;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public boolean isRecoveryEnabled() {
            return recoveryEnabled;
        }

        public void setRecoveryEnabled(boolean recoveryEnabled) {
            this.recoveryEnabled = recoveryEnabled;
        }

        public Duration getRecoveryInitialDelay() {
            return recoveryInitialDelay;
        }

        public void setRecoveryInitialDelay(Duration recoveryInitialDelay) {
            this.recoveryInitialDelay = recoveryInitialDelay;
        }

        public Duration getRecoveryInterval() {
            return recoveryInterval;
        }

        public void setRecoveryInterval(Duration recoveryInterval) {
            this.recoveryInterval = recoveryInterval;
        }
    }

    /**
     * Saga 状态存储类型。
     */
    public enum SagaStore {
        /** 不持久化。 */
        NONE,
        /** JDBC 持久化并启用崩溃恢复。 */
        JDBC
    }

    /**
     * 可由框架自动创建的流程引擎类型。
     */
    public enum EngineType {
        /** 不自动创建流程引擎，由应用提供实现。 */
        NONE,
        /** 使用单进程内存实现，仅适用于开发和测试。 */
        MEMORY,
        /** 使用 JDBC 持久化实现。 */
        JDBC
    }
}
