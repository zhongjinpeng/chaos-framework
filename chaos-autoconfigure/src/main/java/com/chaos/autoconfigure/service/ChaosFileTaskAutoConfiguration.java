package com.chaos.autoconfigure.service;

import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.schedule.PeriodicTask;
import com.chaos.excel.ExcelExports;
import com.chaos.excel.ExcelImports;
import com.chaos.service.task.ExcelFileTaskHelper;
import com.chaos.service.task.FileTaskRepository;
import com.chaos.service.task.FileTaskService;
import com.chaos.service.task.InMemoryFileTaskRepository;
import com.chaos.service.task.JdbcFileTaskRepository;
import com.chaos.service.task.actuate.FileTaskOpsEndpoint;
import com.chaos.storage.ObjectStorageClient;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * 异步文件任务（大批量导入导出）自动装配：存在 {@link ObjectStorageClient} 且配置了
 * {@code chaos.service.file-task.bucket} 时注册 {@link FileTaskService}。
 *
 * <p>单独成类并排在对象存储与 JDBC 自动装配之后，{@code @ConditionalOnBean} 才能看到这两类 Bean。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "com.chaos.autoconfigure.metrics.ChaosMetricsAutoConfiguration",
        "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
        "com.chaos.autoconfigure.storage.ChaosStorageAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration"
})
@ConditionalOnClass(name = {"com.chaos.service.task.FileTaskService", "com.chaos.storage.ObjectStorageClient"})
@ConditionalOnProperty(prefix = "chaos.service.file-task", name = "bucket")
@EnableConfigurationProperties(ChaosServiceProperties.class)
public class ChaosFileTaskAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosFileTaskAutoConfiguration.class);

    /**
     * {@code chaos.service.file-task.store=jdbc} 时使用 JDBC 任务存储。
     */
    @Configuration(proxyBeanMethods = false)
    @Order(1)
    @ConditionalOnClass(JdbcOperations.class)
    @ConditionalOnProperty(prefix = "chaos.service.file-task", name = "store", havingValue = "jdbc")
    static class JdbcStoreConfiguration {

        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnMissingBean
        FileTaskRepository jdbcFileTaskRepository(JdbcOperations jdbcOperations, ChaosServiceProperties properties) {
            return new JdbcFileTaskRepository(jdbcOperations, properties.getFileTask().getTableName());
        }
    }

    /**
     * 核心文件任务仓储、服务与周期清理任务装配（排序在 JDBC 仓储之后、Excel/Actuator 扩展之前）。
     */
    @Configuration(proxyBeanMethods = false)
    @Order(2)
    static class CoreFileTaskConfiguration {

        /**
         * 单进程内存任务存储，仅用于开发：重启丢失记录，多实例时查不到其他实例上的任务。
         */
        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "chaos.service.file-task", name = "store", havingValue = "memory",
                matchIfMissing = true)
        @UnsafeForProduction(value = InMemoryFileTaskRepository.class,
                message = "chaos-service: 生产环境不能使用 InMemoryFileTaskRepository，请设置 chaos.service.file-task.store=jdbc 并建表")
        public FileTaskRepository inMemoryFileTaskRepository() {
            return new InMemoryFileTaskRepository();
        }

        /**
         * 注册文件任务服务。
         */
        @Bean(destroyMethod = "shutdown")
        @ConditionalOnBean({ObjectStorageClient.class, FileTaskRepository.class})
        @ConditionalOnMissingBean
        public FileTaskService fileTaskService(FileTaskRepository fileTaskRepository,
                ObjectStorageClient objectStorageClient, ChaosServiceProperties properties,
                ObjectProvider<Clock> clock, ObjectProvider<ChaosMetrics> metrics) {
            ChaosServiceProperties.FileTask fileTask = properties.getFileTask();
            return new FileTaskService(fileTaskRepository, objectStorageClient, fileTask.getBucket(),
                    fileTask.getConcurrency(), fileTask.getQueueCapacity(), clock.getIfAvailable(Clock::systemUTC),
                    metrics.getIfAvailable(), fileTask.getInstanceId());
        }

        /**
         * 启动时安全回收中断任务：区分 RUNNING 与 PENDING 超时阈值，若显式配置了稳定节点 {@code instance-id} 则同时回收本节点上次运行遗留任务。
         */
        @Bean
        @ConditionalOnBean(FileTaskService.class)
        public SmartInitializingSingleton chaosFileTaskInterruptedSweeper(FileTaskService fileTaskService,
                ChaosServiceProperties properties) {
            return () -> {
                ChaosServiceProperties.FileTask cfg = properties.getFileTask();
                int failed = 0;
                if (cfg.getInstanceId() != null && !cfg.getInstanceId().isBlank()) {
                    failed += fileTaskService.failInterruptedForInstance(cfg.getInstanceId());
                }
                failed += fileTaskService.failInterrupted(cfg.getStaleAfter(), cfg.getPendingStaleAfter());
                if (failed > 0) {
                    LOGGER.warn("Marked {} interrupted file task(s) as FAILED", failed);
                }
            };
        }

        /**
         * 后台周期维护任务：回收崩溃节点遗留的僵死任务，并自动清理超过保留期的终态任务与对象存储文件。
         */
        @Bean
        @ConditionalOnBean(FileTaskService.class)
        @ConditionalOnMissingBean(name = "chaosFileTaskMaintenanceLifecycle")
        public PeriodicTaskLifecycle chaosFileTaskMaintenanceLifecycle(
                FileTaskService fileTaskService,
                ChaosServiceProperties properties,
                ObjectProvider<DistributedLock> distributedLock) {
            ChaosServiceProperties.FileTask cfg = properties.getFileTask();
            Duration interval = cfg.getCleanupInterval();
            Duration effectiveInterval = (interval == null || interval.isZero() || interval.isNegative())
                    ? Duration.ofMinutes(15)
                    : interval;
            boolean scheduleEnabled = interval != null && !interval.isZero() && !interval.isNegative();
            PeriodicTask task = new PeriodicTask(
                    "file-task-maintenance",
                    effectiveInterval,
                    effectiveInterval,
                    () -> {
                        if (!scheduleEnabled) {
                            return;
                        }
                        int swept = fileTaskService.failInterrupted(cfg.getStaleAfter(), cfg.getPendingStaleAfter());
                        int purged = fileTaskService.purgeExpired(cfg.getRetention(),
                                Math.max(1, cfg.getCleanupBatchSize()));
                        if (swept > 0 || purged > 0) {
                            LOGGER.info("File task maintenance completed: swept={}, purged={}", swept, purged);
                        }
                    },
                    distributedLock.getIfAvailable(),
                    Duration.ofMinutes(5));
            return new PeriodicTaskLifecycle(task) {
                @Override
                public void start() {
                    if (scheduleEnabled) {
                        super.start();
                    }
                }
            };
        }
    }

    /**
     * 同时存在 {@code chaos-excel} 时自动注册 {@link ExcelFileTaskHelper}。
     */
    @Configuration(proxyBeanMethods = false)
    @Order(3)
    @ConditionalOnClass({ExcelFileTaskHelper.class, ExcelExports.class, ExcelImports.class})
    static class ExcelHelperConfiguration {

        @Bean
        @ConditionalOnBean(FileTaskService.class)
        @ConditionalOnMissingBean
        ExcelFileTaskHelper excelFileTaskHelper(FileTaskService fileTaskService, ChaosServiceProperties properties) {
            int maxBytes = Math.max(1024, properties.getFileTask().getMaxImportBytes());
            return new ExcelFileTaskHelper(fileTaskService, maxBytes);
        }
    }

    /**
     * 显式开启 {@code chaos.service.file-task.ops-endpoint.enabled=true} 时注册 Actuator 运维端点。
     */
    @Configuration(proxyBeanMethods = false)
    @Order(4)
    @ConditionalOnClass({Endpoint.class, FileTaskOpsEndpoint.class})
    @ConditionalOnProperty(prefix = "chaos.service.file-task.ops-endpoint", name = "enabled", havingValue = "true")
    static class OpsEndpointConfiguration {

        @Bean
        @ConditionalOnBean(FileTaskService.class)
        @ConditionalOnMissingBean
        FileTaskOpsEndpoint chaosFileTasksEndpoint(FileTaskService fileTaskService, ChaosServiceProperties properties) {
            ChaosServiceProperties.FileTask cfg = properties.getFileTask();
            return new FileTaskOpsEndpoint(
                    fileTaskService,
                    cfg.getStaleAfter(),
                    cfg.getPendingStaleAfter(),
                    cfg.getRetention(),
                    cfg.getCleanupBatchSize());
        }
    }
}
