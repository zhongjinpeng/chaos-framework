package com.chaos.process.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.process.jdbc.JdbcSagaStateRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 持久化 Saga 的执行与崩溃恢复测试，使用 H2 与真实建表脚本。
 *
 * @author Michael
 * @since 1.0.0
 */
class PersistentSagaCoordinatorTest {

    private static final Instant START = Instant.parse("2026-12-05T00:00:00Z");

    private JdbcSagaStateRepository repository;

    private final List<String> journal = new ArrayList<>();

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:saga_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-process-schema-h2.sql")).execute(dataSource);
        repository = new JdbcSagaStateRepository(new JdbcTemplate(dataSource));
    }

    /**
     * 在业务事务里执行 Saga：配置了独立事务模板时，进度不随业务事务回滚，崩溃恢复与人工重试仍能看到实例。
     */
    @Test
    void shouldKeepProgressWhenCallerTransactionRollsBack() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:saga_tx_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-process-schema-h2.sql")).execute(dataSource);
        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        repository = new JdbcSagaStateRepository(new JdbcTemplate(dataSource), "chaos_saga_instance", requiresNew);
        SagaDefinition<String> definition = definition("checkout", step("reserve"), failingStep("pay"));
        SagaCoordinator coordinator = coordinator(Clock.fixed(START, ZoneOffset.UTC), definition);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            coordinator.execute(definition, "order-1");
            status.setRollbackOnly();
        });

        assertThat(coordinator.findByStatus(SagaStatus.COMPENSATED, 0, 10)).singleElement()
                .satisfies(stored -> assertThat(stored.compensatedSteps()).containsExactly("pay", "reserve"));
    }

    @Test
    void shouldPersistCompletedSaga() {
        SagaDefinition<String> definition = definition("checkout", step("reserve"), step("pay"));
        SagaCoordinator coordinator = coordinator(Clock.fixed(START, ZoneOffset.UTC), definition);

        SagaExecutionResult result = coordinator.execute(definition, "order-1");

        assertThat(result.completed()).isTrue();
        assertThat(journal).containsExactly("execute:reserve:order-1", "execute:pay:order-1");
        assertThat(coordinator.recover()).isZero();
    }

    @Test
    void shouldPersistCompensationWhenStepFails() {
        SagaDefinition<String> definition = definition("checkout", step("reserve"), failingStep("pay"));
        SagaCoordinator coordinator = coordinator(Clock.fixed(START, ZoneOffset.UTC), definition);

        SagaExecutionResult result = coordinator.execute(definition, "order-1");

        assertThat(result.isCleanlyCompensated()).isTrue();
        assertThat(result.executedSteps()).containsExactly("reserve");
        // 与崩溃恢复一致：失败步骤可能已部分生效，同样补偿
        assertThat(result.compensatedSteps()).containsExactly("pay", "reserve");
        assertThat(journal).containsExactly("execute:reserve:order-1", "compensate:pay:order-1",
                "compensate:reserve:order-1");
        SagaInstance stored = coordinator.findByStatus(SagaStatus.COMPENSATED, 0, 10).get(0);
        assertThat(stored.compensatedSteps()).containsExactly("pay", "reserve");
    }

    @Test
    void shouldCompensateCompletedAndInFlightStepsAfterCrash() {
        SagaDefinition<String> definition = definition("checkout", step("reserve"), step("pay"), step("ship"));
        // 模拟进程在执行 pay 时崩溃：数据库中只有 reserve 完成、状态 RUNNING。
        repository.insert(new SagaInstance("saga-1", "checkout", "", "", "",
                SagaStatus.RUNNING, List.of("reserve"), List.of(), "order-1", null, 0, 1L, START, START));

        SagaCoordinator notYetStale = coordinator(Clock.fixed(START.plusSeconds(60), ZoneOffset.UTC), definition);
        assertThat(notYetStale.recover()).isZero();

        SagaCoordinator recovering = coordinator(Clock.fixed(START.plus(Duration.ofMinutes(10)), ZoneOffset.UTC),
                definition);
        assertThat(recovering.recover()).isEqualTo(1);

        assertThat(journal).containsExactly("compensate:pay:order-1", "compensate:reserve:order-1");
        SagaInstance stored = repository.findById("saga-1").orElseThrow();
        assertThat(stored.status()).isEqualTo(SagaStatus.COMPENSATED);
        assertThat(stored.completedSteps()).containsExactly("reserve", "pay");
        assertThat(recovering.recover()).isZero();
    }

    @Test
    void shouldRetryFailedCompensationUntilMaxAttempts() {
        AtomicInteger failuresLeft = new AtomicInteger(1);
        SagaStep<String> flaky = new SagaStep<>() {
            @Override
            public String name() {
                return "reserve";
            }

            @Override
            public void execute(String context) {
                journal.add("execute:reserve:" + context);
            }

            @Override
            public void compensate(String context) {
                if (failuresLeft.getAndDecrement() > 0) {
                    throw new IllegalStateException("inventory unavailable");
                }
                journal.add("compensate:reserve:" + context);
            }
        };
        SagaDefinition<String> definition = definition("checkout", flaky, failingStep("pay"));
        SagaCoordinator coordinator = coordinator(Clock.fixed(START, ZoneOffset.UTC), definition);

        SagaExecutionResult result = coordinator.execute(definition, "order-1");
        assertThat(result.compensationFailures()).hasSize(1);

        SagaCoordinator later = coordinator(Clock.fixed(START.plus(Duration.ofMinutes(10)), ZoneOffset.UTC),
                definition);
        assertThat(later.recover()).isEqualTo(1);
        assertThat(journal).endsWith("compensate:reserve:order-1");
    }

    @Test
    void shouldRejectUnregisteredDefinitionWhenPersistent() {
        SagaDefinition<String> registered = definition("checkout", step("reserve"));
        SagaDefinition<String> unregistered = definition("refund", step("refund"));
        SagaCoordinator coordinator = coordinator(Clock.fixed(START, ZoneOffset.UTC), registered);

        assertThatThrownBy(() -> coordinator.execute(unregistered, "order-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not registered");
    }

    @Test
    void shouldStopExecutingWhenRecoveryTookOver() {
        SagaStep<String> slowStep = new SagaStep<>() {
            @Override
            public String name() {
                return "reserve";
            }

            @Override
            public void execute(String context) {
                // 模拟单步耗时超过 staleAfter：执行期间恢复任务接管了实例。
                SagaInstance running = repository.findRecoverable(START.plus(Duration.ofDays(1)), 5, 10).get(0);
                repository.update(new SagaInstance(running.sagaId(), running.sagaName(), running.tenantId(),
                        running.userId(), running.traceId(), SagaStatus.COMPENSATING, List.of("reserve"), List.of(), running.context(), null, 0, running.version() + 1,
                        running.createdAt(), START), running.version());
            }

            @Override
            public void compensate(String context) {
                journal.add("compensate:reserve:" + context);
            }
        };
        SagaDefinition<String> definition = definition("checkout", slowStep, step("pay"));
        SagaCoordinator coordinator = coordinator(Clock.fixed(START, ZoneOffset.UTC), definition);

        SagaExecutionResult result = coordinator.execute(definition, "order-1");

        assertThat(result.completed()).isFalse();
        assertThat(result.failure()).hasMessageContaining("taken over");
        assertThat(journal).doesNotContain("execute:pay:order-1");
    }

    @Test
    void shouldRestoreRequestContextDuringRecoverAndUnblockUnregisteredHeadOfLine() {
        List<String> observedContexts = new ArrayList<>();
        SagaStep<String> tenantAwareStep = new SagaStep<>() {
            @Override
            public String name() {
                return "reserve";
            }

            @Override
            public void execute(String context) {
                observedContexts.add("exec:" + RequestContext.tenantId() + ":" + RequestContext.userId());
            }

            @Override
            public void compensate(String context) {
                String traceId = RequestContext.current().map(RequestContextSnapshot::traceId).orElse("");
                observedContexts.add("comp:" + RequestContext.tenantId() + ":" + RequestContext.userId() + ":" + traceId);
            }
        };
        SagaDefinition<String> definition = definition("checkout", tenantAwareStep, step("pay"));

        // 放入一条未注册的旧 Saga（时间更早），验证 batchSize=1 时第一轮推进 updated_at 后第二轮不再阻塞真实 Saga
        repository.insert(new SagaInstance("dead-head", "obsolete-saga", "tenant-x", "u-x", "tr-x",
                SagaStatus.RUNNING, List.of("step1"), List.of(), "ctx", null, 0, 1L,
                START.minusSeconds(120), START.minusSeconds(120)));
        repository.insert(new SagaInstance("saga-tenant-1", "checkout", "tenant-vip", "user-77", "trace-abc",
                SagaStatus.RUNNING, List.of("reserve"), List.of(), "order-vip", null, 0, 1L,
                START, START));

        SagaCoordinator batchOneRecoverer = new SagaCoordinator(
                null, repository, List.of(definition),
                Clock.fixed(START.plus(Duration.ofMinutes(10)), ZoneOffset.UTC),
                Duration.ofMinutes(5), 3, 1);

        try {
            RequestContext.clear();
            // 第一轮遇到未注册 dead-head，推进其 updated_at 退避
            assertThat(batchOneRecoverer.recover()).isZero();
            assertThat(repository.findById("dead-head").orElseThrow().updatedAt())
                    .isEqualTo(START.plus(Duration.ofMinutes(10)));
            // 第二轮 dead-head 已退避，不再队头阻塞，成功恢复 saga-tenant-1 并还原租户/用户/trace 上下文
            assertThat(batchOneRecoverer.recover()).isEqualTo(1);
            assertThat(observedContexts).containsExactly("comp:tenant-vip:user-77:trace-abc");
            assertThat(RequestContext.current()).isEmpty();
        } finally {
            RequestContext.clear();
        }
    }

    @Test
    void shouldSupportFindByStatusManualRetryMarkResolvedAndDeleteTerminal() {
        AtomicInteger failCount = new AtomicInteger(5);
        SagaStep<String> step = new SagaStep<>() {
            @Override
            public String name() {
                return "deduct";
            }

            @Override
            public void execute(String context) {
            }

            @Override
            public void compensate(String context) {
                if (failCount.getAndDecrement() > 0) {
                    throw new IllegalStateException("downstream down");
                }
                journal.add("manual-compensated:" + RequestContext.tenantId() + ":" + context);
            }
        };
        SagaDefinition<String> definition = definition("payment", step, failingStep("settle"));
        SagaCoordinator coordinator = new SagaCoordinator(
                null, repository, List.of(definition),
                Clock.fixed(START, ZoneOffset.UTC), Duration.ofMinutes(5), 1, 10);

        RequestContext.set(new RequestContextSnapshot("tr-9", "sp-9", "tenant-m", "user-m", "app", ""));
        try {
            SagaExecutionResult res = coordinator.execute(definition, "pay-1");
            assertThat(res.compensationFailures()).hasSize(1);
        } finally {
            RequestContext.clear();
        }

        List<SagaInstance> failed = coordinator.findByStatus(SagaStatus.COMPENSATION_FAILED, 0, 10);
        assertThat(failed).hasSize(1);
        String sagaId = failed.getFirst().sagaId();
        assertThat(failed.getFirst().tenantId()).isEqualTo("tenant-m");

        failCount.set(0);
        assertThat(coordinator.retryCompensation(sagaId)).isTrue();
        assertThat(journal).contains("manual-compensated:tenant-m:pay-1");
        assertThat(repository.findById(sagaId).orElseThrow().status()).isEqualTo(SagaStatus.COMPENSATED);

        repository.insert(new SagaInstance("saga-manual-resolve", "payment", "tenant-m", "user-m", "tr-10",
                SagaStatus.COMPENSATION_FAILED, List.of("deduct"), List.of(), "pay-2", "err", 3, 1L, START, START));
        assertThat(coordinator.markResolved("saga-manual-resolve", "fixed via ticket #102")).isTrue();
        SagaInstance resolved = repository.findById("saga-manual-resolve").orElseThrow();
        assertThat(resolved.status()).isEqualTo(SagaStatus.COMPENSATED);
        assertThat(resolved.lastError()).contains("RESOLVED: fixed via ticket #102");

        int deleted = coordinator.deleteTerminalBefore(START.plusSeconds(60), 10);
        assertThat(deleted).isEqualTo(2);
        assertThat(repository.findById(sagaId)).isEmpty();
        assertThat(repository.findById("saga-manual-resolve")).isEmpty();
    }

    @Test
    void shouldMoveUndecodableContextToCompensationFailedAndContinueBatch() {
        SagaDefinition<String> definition = new SagaDefinition<>("checkout", List.of(step("reserve"), step("pay")),
                context -> context, data -> {
                    if (data.startsWith("legacy:")) {
                        throw new IllegalArgumentException("unknown context type");
                    }
                    return data;
                });
        repository.insert(new SagaInstance("saga-legacy", "checkout", "", "", "",
                SagaStatus.COMPENSATING, List.of("reserve"), List.of(), "legacy:order-0", null, 0, 1L,
                START.minusSeconds(60), START.minusSeconds(60)));
        repository.insert(new SagaInstance("saga-ok", "checkout", "", "", "",
                SagaStatus.RUNNING, List.of("reserve"), List.of(), "order-1", null, 0, 1L, START, START));
        Clock later = Clock.fixed(START.plus(Duration.ofMinutes(10)), ZoneOffset.UTC);
        SagaCoordinator coordinator = new SagaCoordinator(null, repository, List.of(definition), later,
                Duration.ofMinutes(5), 3, 10);

        assertThat(coordinator.recover()).isEqualTo(2);

        SagaInstance legacy = repository.findById("saga-legacy").orElseThrow();
        assertThat(legacy.status()).isEqualTo(SagaStatus.COMPENSATION_FAILED);
        assertThat(legacy.attempts()).isGreaterThanOrEqualTo(3);
        assertThat(legacy.lastError()).contains("cannot be decoded").contains("unknown context type");
        assertThat(repository.findById("saga-ok").orElseThrow().status()).isEqualTo(SagaStatus.COMPENSATED);
        assertThat(journal).containsExactly("compensate:pay:order-1", "compensate:reserve:order-1");
        // 已转人工，不再被自动恢复
        assertThat(coordinator.recover()).isZero();
    }

    @Test
    void shouldCountRecoveryAttemptsAndGiveUpOnRepeatedlyInterruptedCompensation() {
        SagaDefinition<String> definition = definition("checkout", step("reserve"), step("pay"));
        // 模拟每次恢复都在补偿途中崩溃：实例停在 COMPENSATING，恢复任务每次接管都计数
        repository.insert(new SagaInstance("saga-crashy", "checkout", "", "", "",
                SagaStatus.COMPENSATING, List.of("reserve"), List.of(), "order-1", "boom", 3, 1L, START, START));
        SagaCoordinator coordinator = coordinator(
                Clock.fixed(START.plus(Duration.ofMinutes(10)), ZoneOffset.UTC), definition);

        assertThat(coordinator.recover()).isEqualTo(1);

        SagaInstance stored = repository.findById("saga-crashy").orElseThrow();
        assertThat(stored.status()).isEqualTo(SagaStatus.COMPENSATION_FAILED);
        assertThat(stored.lastError()).contains("attempts exhausted").contains("boom");
        assertThat(journal).isEmpty();
        assertThat(coordinator.recover()).isZero();

        // 次数未耗尽的 COMPENSATING 实例照常补偿，并计入一次恢复尝试
        repository.insert(new SagaInstance("saga-once", "checkout", "", "", "",
                SagaStatus.COMPENSATING, List.of("reserve"), List.of(), "order-2", null, 1, 1L, START, START));
        assertThat(coordinator.recover()).isEqualTo(1);
        SagaInstance recovered = repository.findById("saga-once").orElseThrow();
        assertThat(recovered.status()).isEqualTo(SagaStatus.COMPENSATED);
        assertThat(recovered.attempts()).isEqualTo(2);
    }

    @Test
    void shouldIsolatePerInstanceRecoveryFailures() {
        SagaDefinition<String> definition = definition("checkout", step("reserve"), step("pay"));
        SagaStateRepository flaky = new SagaStateRepository() {
            @Override
            public void insert(SagaInstance instance) {
                repository.insert(instance);
            }

            @Override
            public boolean update(SagaInstance instance, long expectedVersion) {
                if (instance.sagaId().equals("saga-broken")) {
                    throw new IllegalStateException("database unavailable");
                }
                return repository.update(instance, expectedVersion);
            }

            @Override
            public java.util.Optional<SagaInstance> findById(String sagaId) {
                return repository.findById(sagaId);
            }

            @Override
            public List<SagaInstance> findRecoverable(Instant staleBefore, int maxAttempts, int limit) {
                return repository.findRecoverable(staleBefore, maxAttempts, limit);
            }
        };
        repository.insert(new SagaInstance("saga-broken", "checkout", "", "", "",
                SagaStatus.RUNNING, List.of("reserve"), List.of(), "order-0", null, 0, 1L,
                START.minusSeconds(60), START.minusSeconds(60)));
        repository.insert(new SagaInstance("saga-healthy", "checkout", "", "", "",
                SagaStatus.RUNNING, List.of("reserve"), List.of(), "order-1", null, 0, 1L, START, START));
        SagaCoordinator coordinator = new SagaCoordinator(null, flaky, List.of(definition),
                Clock.fixed(START.plus(Duration.ofMinutes(10)), ZoneOffset.UTC), Duration.ofMinutes(5), 3, 10);

        assertThat(coordinator.recover()).isEqualTo(1);
        assertThat(repository.findById("saga-healthy").orElseThrow().status()).isEqualTo(SagaStatus.COMPENSATED);
        assertThat(repository.findById("saga-broken").orElseThrow().status()).isEqualTo(SagaStatus.RUNNING);
    }

    @SafeVarargs
    private static SagaDefinition<String> definition(String name, SagaStep<String>... steps) {
        return new SagaDefinition<>(name, List.of(steps), context -> context, data -> data);
    }

    private SagaCoordinator coordinator(Clock clock, SagaDefinition<?> definition) {
        return new SagaCoordinator(null, repository, List.of(definition), clock, Duration.ofMinutes(5), 3, 10);
    }

    private SagaStep<String> step(String name) {
        return new SagaStep<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void execute(String context) {
                journal.add("execute:" + name + ":" + context);
            }

            @Override
            public void compensate(String context) {
                journal.add("compensate:" + name + ":" + context);
            }
        };
    }

    private SagaStep<String> failingStep(String name) {
        return new SagaStep<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void execute(String context) {
                throw new IllegalStateException(name + " failed");
            }

            @Override
            public void compensate(String context) {
                journal.add("compensate:" + name + ":" + context);
            }
        };
    }
}
