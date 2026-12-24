package com.chaos.process.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.process.DefaultProcessEngine;
import com.chaos.process.ProcessDefinition;
import com.chaos.process.ProcessInstanceCommand;
import com.chaos.process.ProcessNode;
import com.chaos.process.ProcessTransition;
import com.chaos.process.jdbc.JdbcSagaStateRepository;
import com.chaos.process.saga.SagaCoordinator;
import com.chaos.process.saga.SagaDefinition;
import com.chaos.process.saga.SagaInstance;
import com.chaos.process.saga.SagaStatus;
import com.chaos.process.saga.SagaStep;
import com.chaos.process.support.InMemoryProcessStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * 流程引擎与 Saga 运维端点测试。
 */
class ProcessOpsEndpointTest {

    private static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");

    private JdbcSagaStateRepository sagaRepository;

    private DefaultProcessEngine processEngine;

    private ProcessOpsEndpoint endpoint;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:proc_ops_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-process-schema-h2.sql")).execute(dataSource);
        sagaRepository = new JdbcSagaStateRepository(new JdbcTemplate(dataSource));
        SagaStep<String> step = new SagaStep<>() {
            @Override
            public String name() {
                return "reserve";
            }

            @Override
            public void execute(String context) {
            }

            @Override
            public void compensate(String context) {
            }
        };
        SagaDefinition<String> sagaDef = new SagaDefinition<>("checkout", List.of(step), c -> c, d -> d);
        Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);
        SagaCoordinator coordinator = new SagaCoordinator(
                null, sagaRepository, List.of(sagaDef), fixedClock, Duration.ofMinutes(5), 3, 10);
        processEngine = new DefaultProcessEngine(
                new InMemoryProcessStore(), Clock.fixed(NOW.minus(Duration.ofDays(40)), ZoneOffset.UTC),
                null, List.of(), List.of());
        processEngine.register(new ProcessDefinition("quick", 1,
                List.of(ProcessNode.start("s"), ProcessNode.end("e")),
                List.of(new ProcessTransition("s", "START", "e"))));
        endpoint = new ProcessOpsEndpoint(coordinator, processEngine, fixedClock);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldInspectRetryResolveAndPurgeRecords() {
        sagaRepository.insert(new SagaInstance(
                "s-fail-1", "checkout", "t1", "u1", "tr1", SagaStatus.COMPENSATION_FAILED,
                List.of("reserve"), List.of(), "ord-1", "err", 3, 1L, NOW.minusSeconds(600), NOW.minusSeconds(600)));
        sagaRepository.insert(new SagaInstance(
                "s-resolve-1", "checkout", "t1", "u1", "tr2", SagaStatus.COMPENSATION_FAILED,
                List.of("reserve"), List.of(), "ord-2", "err", 3, 1L, NOW.minus(Duration.ofDays(40)),
                NOW.minus(Duration.ofDays(40))));

        Map<String, Object> inspected = endpoint.inspectSagas(null, 0, 10);
        assertThat((List<?>) inspected.get("items")).hasSize(2);

        assertThat(endpoint.handleSaga("s-fail-1", "retry", null)).containsEntry("succeeded", true);
        assertThat(endpoint.handleSaga("s-resolve-1", "resolve", "manual fix")).containsEntry("succeeded", true);

        processEngine.start(new ProcessInstanceCommand("t1", "quick", "DOC", "D1", null, Map.of(), "r1", "u1"));
        // 保留期低于最小保留期（默认 1 天）时拒绝，不能一次调用删除全部终态记录
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> endpoint.purgeTerminalRecords(Duration.ZERO, 100))
                .isInstanceOf(org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException.class)
                .hasMessageContaining("minimum retention");
        Map<String, Object> purged = endpoint.purgeTerminalRecords(Duration.ofDays(1), 100);
        assertThat((Integer) purged.get("deletedProcesses")).isEqualTo(1);
    }

    /**
     * 最小保留期可由调用方（自动装配按配置项）调整；为空或负数时回到默认值。
     */
    @Test
    void shouldHonourConfiguredMinimumRetention() {
        Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);
        SagaCoordinator coordinator = new SagaCoordinator(
                null, sagaRepository, List.of(), fixedClock, Duration.ofMinutes(5), 3, 10);
        ProcessOpsEndpoint relaxed = new ProcessOpsEndpoint(coordinator, null, fixedClock, Duration.ZERO);
        assertThat(relaxed.purgeTerminalRecords(Duration.ZERO, 10)).containsEntry("deletedSagas", 0);

        ProcessOpsEndpoint defaulted = new ProcessOpsEndpoint(coordinator, null, fixedClock, Duration.ofDays(-1));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> defaulted.purgeTerminalRecords(Duration.ofHours(1), 10))
                .isInstanceOf(org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException.class);
    }
}
