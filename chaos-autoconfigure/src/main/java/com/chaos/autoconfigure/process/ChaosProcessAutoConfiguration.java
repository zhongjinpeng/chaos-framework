package com.chaos.autoconfigure.process;

import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.StorageJson;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.schedule.PeriodicTask;
import com.chaos.process.DefaultProcessEngine;
import com.chaos.process.ProcessDefinition;
import com.chaos.process.ProcessEngine;
import com.chaos.process.ProcessServiceTask;
import com.chaos.process.ProcessStore;
import com.chaos.process.actuate.ProcessOpsEndpoint;
import com.chaos.process.event.ProcessEventListener;
import com.chaos.process.jdbc.JdbcProcessStore;
import com.chaos.process.jdbc.JdbcSagaStateRepository;
import com.chaos.process.saga.SagaCoordinator;
import com.chaos.process.saga.SagaDefinition;
import com.chaos.process.saga.SagaStateRepository;
import com.chaos.process.statemachine.StateMachineEngine;
import com.chaos.process.support.InMemoryProcessStore;
import tools.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ClassUtils;

/**
 * 流程引擎自动装配。
 *
 * <p>流程引擎由 {@link ProcessStore} 决定存储：{@code chaos.process.engine=memory}（默认，仅开发）或 {@code jdbc}；
 * {@code none} 时不注册引擎，由应用自行提供。内存存储会被统一生产安全检查识别，生产环境默认阻断启动。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "com.chaos.autoconfigure.metrics.ChaosMetricsAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"
})
@ConditionalOnClass(name = "com.chaos.process.ProcessEngine")
@EnableConfigurationProperties(ChaosProcessProperties.class)
public class ChaosProcessAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosProcessAutoConfiguration.class);

    /**
     * 历史数据清理单轮最长耗时；实际预算取它与清理间隔一半中的较小者。
     */
    private static final Duration MAX_RETENTION_ROUND = Duration.ofMinutes(5);

    /**
     * 注册接入统一治理指标的无状态状态机引擎。
     */
    @Bean
    @ConditionalOnMissingBean(StateMachineEngine.class)
    public StateMachineEngine stateMachineEngine(ObjectProvider<ChaosMetrics> metricsProvider) {
        return new StateMachineEngine(metricsProvider.getIfAvailable());
    }

    /**
     * 注册 Saga 协调器。存在 {@link SagaStateRepository} 时持久化进度，并注册容器中全部 {@link SagaDefinition} 以便崩溃恢复。
     */
    @Bean
    @ConditionalOnMissingBean(SagaCoordinator.class)
    public SagaCoordinator sagaCoordinator(
            ObjectProvider<ChaosMetrics> metricsProvider,
            ObjectProvider<SagaStateRepository> sagaStateRepository,
            ObjectProvider<SagaDefinition<?>> sagaDefinitions,
            ChaosProcessProperties properties) {
        ChaosProcessProperties.Saga saga = properties.getSaga();
        return new SagaCoordinator(metricsProvider.getIfAvailable(), sagaStateRepository.getIfAvailable(),
                sagaDefinitions.orderedStream().toList(), Clock.systemUTC(), saga.getStaleAfter(),
                saga.getMaxAttempts(), saga.getBatchSize());
    }

    /**
     * 存在 Saga 状态存储时，注册周期性的崩溃恢复任务；有分布式锁时同一时刻只有一个实例执行。
     */
    @Bean
    @ConditionalOnBean(SagaStateRepository.class)
    @ConditionalOnProperty(prefix = "chaos.process.saga", name = "recovery-enabled", havingValue = "true",
            matchIfMissing = true)
    @ConditionalOnMissingBean(name = "chaosSagaRecoveryTask")
    public PeriodicTaskLifecycle chaosSagaRecoveryTask(SagaCoordinator sagaCoordinator,
            ChaosProcessProperties properties, ObjectProvider<DistributedLock> distributedLock) {
        ChaosProcessProperties.Saga saga = properties.getSaga();
        return new PeriodicTaskLifecycle(new PeriodicTask("saga-recovery", saga.getRecoveryInitialDelay(),
                saga.getRecoveryInterval(), () -> {
                    int recovered = sagaCoordinator.recover();
                    if (recovered > 0) {
                        LOGGER.info("Saga recovery handled {} instance(s)", recovered);
                    }
                }, distributedLock.getIfAvailable(), saga.getStaleAfter()));
    }

    /**
     * 启动期校验显式配置的 JDBC 流程存储或 JDBC Saga 状态存储是否具备所需基础设施（避免静默跳过创建 Bean）。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosProcessInfrastructureVerifier")
    public SmartInitializingSingleton chaosProcessInfrastructureVerifier(
            ChaosProcessProperties properties,
            ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            ClassLoader classLoader = beanFactory.getBeanClassLoader() != null
                    ? beanFactory.getBeanClassLoader()
                    : ChaosProcessAutoConfiguration.class.getClassLoader();
            if (properties.getEngine() == ChaosProcessProperties.EngineType.JDBC
                    && beanFactory.getBeanNamesForType(ProcessStore.class, false, false).length == 0
                    && beanFactory.getBeanNamesForType(ProcessEngine.class, false, false).length == 0) {
                boolean hasJdbc = hasBeanByClassName(
                        beanFactory, classLoader, "org.springframework.jdbc.core.JdbcOperations");
                throw new ChaosDiagnosticException(new ChaosDiagnostic(
                        "流程引擎已配置 chaos.process.engine=jdbc，但缺少 JDBC 基础设施 Bean，无法创建 JdbcProcessStore",
                        List.of(hasJdbc
                                ? "容器中存在 JdbcOperations，但缺少 PlatformTransactionManager（或 Jackson ObjectMapper 类依赖）"
                                : "类路径或容器中缺少 JdbcOperations（未引入 spring-boot-starter-jdbc 或未配置 spring.datasource.*）"),
                        List.of(
                                "引入 spring-boot-starter-jdbc（或 com.chaos:chaos-mybatis-starter）并配置 spring.datasource.*",
                                "仅本地开发测试时可将 chaos.process.engine 改为 memory，或设为 none 自行提供 ProcessEngine")));
            }
            if (properties.getSaga().getStore() == ChaosProcessProperties.SagaStore.JDBC
                    && beanFactory.getBeanNamesForType(SagaStateRepository.class, false, false).length == 0) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "Saga 协调器已配置 chaos.process.saga.store=jdbc，但缺少 JdbcOperations Bean",
                        "chaos.process.saga.store=jdbc 需要 JdbcOperations 访问 chaos_saga_instance 表，当前容器中不存在 JdbcOperations",
                        "引入 spring-boot-starter-jdbc（或 com.chaos:chaos-mybatis-starter）并配置 spring.datasource.*，"
                                + "或将 chaos.process.saga.store 改回 none"));
            }
        };
    }

    private static boolean hasBeanByClassName(
            ConfigurableListableBeanFactory beanFactory,
            ClassLoader classLoader,
            String className) {
        if (!ClassUtils.isPresent(className, classLoader)) {
            return false;
        }
        Class<?> type = ClassUtils.resolveClassName(className, classLoader);
        return beanFactory.getBeanNamesForType(type, false, false).length > 0;
    }

    /**
     * 注册流程能力与 Saga 持久化的生产安全检查器。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosProcessProductionSafetyChecker")
    public SmartInitializingSingleton chaosProcessProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            if (beanFactory.getBeanNamesForType(ProductionSafetyEnforcer.class, true, false).length == 0) {
                new ProductionSafetyEnforcer(environment, beanFactory).afterSingletonsInstantiated();
            }
            if (!ProductionSafety.isProductionEnvironment(environment)) {
                return;
            }
            String[] sagaDefinitionNames = beanFactory.getBeanNamesForType(SagaDefinition.class, false, false);
            String[] sagaRepoNames = beanFactory.getBeanNamesForType(SagaStateRepository.class, false, false);
            if (sagaDefinitionNames.length > 0 && sagaRepoNames.length == 0) {
                ProductionSafety.report(environment, List.of(
                        "chaos-process: 容器已注册 SagaDefinition（" + String.join(", ", sagaDefinitionNames)
                                + "），但未启用持久化 Saga 状态存储（chaos.process.saga.store=none），"
                                + "生产环境崩溃后无法自动补偿；请设置 chaos.process.saga.store=jdbc 并执行建表脚本"));
            }
        };
    }

    /**
     * 注册流程引擎：存在 {@link ProcessStore} 时生效。事件同时交给容器中的 {@link ProcessEventListener} Bean
     * 与 Spring 事件机制（业务用 {@code @EventListener} 监听具体事件类型）。
     */
    @Bean
    @ConditionalOnBean(ProcessStore.class)
    @ConditionalOnMissingBean(ProcessEngine.class)
    public DefaultProcessEngine processEngine(ProcessStore processStore, ObjectProvider<ChaosMetrics> metricsProvider,
            ObjectProvider<ProcessEventListener> listeners, ObjectProvider<ProcessServiceTask> serviceTasks,
            ApplicationEventPublisher applicationEventPublisher, ObjectProvider<Clock> clock,
            ChaosProcessProperties properties) {
        List<ProcessEventListener> allListeners = new ArrayList<>(listeners.orderedStream().toList());
        allListeners.add(applicationEventPublisher::publishEvent);
        return new DefaultProcessEngine(processStore, clock.getIfAvailable(Clock::systemUTC),
                metricsProvider.getIfAvailable(), allListeners, serviceTasks.orderedStream().toList(),
                properties.isStrictVariableWrites());
    }

    /**
     * 启动时注册容器中的全部 {@link ProcessDefinition} Bean；相同内容重复注册无副作用，内容变化但版本号未变时启动失败。
     */
    @Bean
    @ConditionalOnBean(ProcessStore.class)
    public SmartInitializingSingleton chaosProcessDefinitionRegistrar(ObjectProvider<ProcessEngine> processEngine,
            ObjectProvider<ProcessDefinition> definitions) {
        return () -> {
            ProcessEngine engine = processEngine.getIfAvailable();
            if (engine != null) {
                definitions.orderedStream().forEach(engine::register);
            }
        };
    }

    /**
     * 定时标记超过办理时限的任务并发出 {@code ProcessTaskOverdueEvent}；有分布式锁时同一时刻只有一个实例扫描。
     */
    @Bean
    @ConditionalOnBean(ProcessStore.class)
    @ConditionalOnProperty(prefix = "chaos.process.overdue", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    @ConditionalOnMissingBean(name = "chaosProcessOverdueTask")
    public PeriodicTaskLifecycle chaosProcessOverdueTask(ProcessEngine processEngine, ChaosProcessProperties properties,
            ObjectProvider<Clock> clock, ObjectProvider<DistributedLock> distributedLock) {
        ChaosProcessProperties.Overdue overdue = properties.getOverdue();
        Clock effectiveClock = clock.getIfAvailable(Clock::systemUTC);
        return new PeriodicTaskLifecycle(new PeriodicTask("process-overdue", overdue.getInterval(),
                overdue.getInterval(), () -> {
                    int marked = processEngine.markOverdueTasks(effectiveClock.instant(), overdue.getBatchSize());
                    if (marked > 0) {
                        LOGGER.info("Marked {} overdue process task(s)", marked);
                    }
                }, distributedLock.getIfAvailable(), overdue.getInterval().multipliedBy(5)));
    }

    /**
     * 开启 {@code chaos.process.retention.enabled=true} 时定期清理已结束的流程实例与终态 Saga 记录；
     * 有分布式锁时同一时刻只有一个实例清理。
     */
    @Bean
    @ConditionalOnProperty(prefix = "chaos.process.retention", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "chaosProcessRetentionTask")
    public PeriodicTaskLifecycle chaosProcessRetentionTask(ObjectProvider<ProcessEngine> processEngine,
            SagaCoordinator sagaCoordinator, ChaosProcessProperties properties, ObjectProvider<Clock> clock,
            ObjectProvider<DistributedLock> distributedLock) {
        ChaosProcessProperties.Retention retention = properties.getRetention();
        Clock effectiveClock = clock.getIfAvailable(Clock::systemUTC);
        return new PeriodicTaskLifecycle(new PeriodicTask("process-retention", retention.getInterval(),
                retention.getInterval(), () -> {
                    Instant before = effectiveClock.instant().minus(retention.getKeep());
                    ProcessEngine engine = processEngine.getIfAvailable();
                    int batchSize = retention.getBatchSize();
                    // 每轮按批循环直到清完或用完时间预算（间隔的一半，最多 5 分钟）：每轮只删一批时，
                    // 每天新增超过 batch-size × 24 条的系统永远清不完积压
                    Duration budget = retention.getInterval().dividedBy(2).compareTo(MAX_RETENTION_ROUND) > 0
                            ? MAX_RETENTION_ROUND : retention.getInterval().dividedBy(2);
                    long deadline = System.nanoTime() + budget.toNanos();
                    int processes = 0;
                    int sagas = 0;
                    boolean processesLeft = engine != null;
                    boolean sagasLeft = true;
                    while ((processesLeft || sagasLeft) && System.nanoTime() < deadline) {
                        if (processesLeft) {
                            int purged = engine.purgeCompletedBefore(before, batchSize);
                            processes += purged;
                            processesLeft = purged >= batchSize;
                        }
                        if (sagasLeft) {
                            int purged = sagaCoordinator.deleteTerminalBefore(before, batchSize);
                            sagas += purged;
                            sagasLeft = purged >= batchSize;
                        }
                    }
                    if (processes > 0 || sagas > 0) {
                        LOGGER.info("Purged {} ended process instance(s) and {} terminal saga(s) before {}",
                                processes, sagas, before);
                    }
                }, distributedLock.getIfAvailable(), retention.getInterval()));
    }

    /**
     * 内存存储，仅用于开发和测试。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "chaos.process", name = "engine", havingValue = "memory", matchIfMissing = true)
    static class InMemoryStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean(ProcessStore.class)
        @UnsafeForProduction(value = InMemoryProcessStore.class,
                message = "chaos-process: 生产环境不能使用内存流程存储，请设置 chaos.process.engine=jdbc 并执行建表脚本")
        InMemoryProcessStore inMemoryProcessStore() {
            return new InMemoryProcessStore();
        }
    }

    /**
     * JDBC 存储。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcOperations.class, JdbcProcessStore.class, ObjectMapper.class, TransactionTemplate.class})
    @ConditionalOnProperty(prefix = "chaos.process", name = "engine", havingValue = "jdbc")
    static class JdbcStoreConfiguration {

        @Bean
        @ConditionalOnBean({JdbcOperations.class, PlatformTransactionManager.class})
        @ConditionalOnMissingBean(ProcessStore.class)
        JdbcProcessStore jdbcProcessStore(JdbcOperations jdbc, ObjectProvider<ObjectMapper> mapper,
                PlatformTransactionManager transactionManager, ChaosProcessProperties properties) {
            return new JdbcProcessStore(jdbc, StorageJson.mapper(mapper),
                    new TransactionTemplate(transactionManager), properties.getTablePrefix());
        }
    }

    /**
     * {@code chaos.process.saga.store=jdbc} 时注册 JDBC Saga 状态存储。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcOperations.class, JdbcSagaStateRepository.class, TransactionTemplate.class})
    @ConditionalOnProperty(prefix = "chaos.process.saga", name = "store", havingValue = "jdbc")
    static class JdbcSagaStoreConfiguration {

        /**
         * 存在唯一事务管理器时，Saga 进度在独立事务（{@code REQUIRES_NEW}）中提交，在 {@code @Transactional}
         * 方法里执行 Saga 时进度不会随业务事务回滚，崩溃后也能被恢复任务看到。
         *
         * <p>代价：在事务方法里执行的 Saga 每次写进度都要在外层事务占着的连接之外再借一个连接。并发执行的此类 Saga
         * 数接近连接池上限时，所有线程都握着一个连接等第二个，直到借连接超时。连接池容量应大于并发执行的事务内 Saga 数，
         * 启动时会记录一次 WARN 提示。</p>
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnMissingBean(SagaStateRepository.class)
        JdbcSagaStateRepository jdbcSagaStateRepository(JdbcOperations jdbcOperations,
                ChaosProcessProperties properties, ObjectProvider<PlatformTransactionManager> transactionManager) {
            PlatformTransactionManager manager = transactionManager.getIfUnique();
            TransactionTemplate writeTransaction = null;
            if (manager != null) {
                writeTransaction = new TransactionTemplate(manager);
                writeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                LOGGER.warn("Saga progress is written in REQUIRES_NEW transactions: a saga executed inside a "
                        + "@Transactional method holds two connections at once. Size the connection pool above the "
                        + "number of concurrent sagas run in transactions, or the pool can be exhausted and requests "
                        + "time out waiting for a second connection");
            } else {
                LOGGER.warn("No unique PlatformTransactionManager found, saga progress joins the caller's transaction; "
                        + "do not execute persistent sagas inside @Transactional methods");
            }
            return new JdbcSagaStateRepository(jdbcOperations, properties.getSaga().getTableName(), writeTransaction);
        }
    }

    /**
     * 可选注册流程与 Saga 运维 Actuator 端点（默认关闭）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({Endpoint.class, ProcessOpsEndpoint.class})
    @ConditionalOnProperty(prefix = "chaos.process.ops-endpoint", name = "enabled", havingValue = "true")
    static class ProcessOpsEndpointConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ProcessOpsEndpoint chaosProcessOpsEndpoint(
                SagaCoordinator sagaCoordinator,
                ObjectProvider<ProcessEngine> processEngineProvider,
                ObjectProvider<Clock> clockProvider,
                ChaosProcessProperties properties,
                ObjectProvider<com.chaos.core.ops.OpsAuditRecorder> opsAuditRecorder) {
            return new ProcessOpsEndpoint(
                    sagaCoordinator,
                    processEngineProvider.getIfAvailable(),
                    clockProvider.getIfAvailable(Clock::systemUTC),
                    properties.getOpsEndpoint().getMinRetention())
                    .setOpsAuditRecorder(opsAuditRecorder.getIfAvailable());
        }
    }
}
