package com.chaos.autoconfigure.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.process.DefaultProcessEngine;
import com.chaos.process.ProcessDefinition;
import com.chaos.process.ProcessEngine;
import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessInstanceCommand;
import com.chaos.process.ProcessInstanceStatus;
import com.chaos.process.ProcessNode;
import com.chaos.process.ProcessTransition;
import com.chaos.process.actuate.ProcessOpsEndpoint;
import com.chaos.process.event.ProcessCompletedEvent;
import com.chaos.process.jdbc.JdbcProcessStore;
import com.chaos.process.jdbc.JdbcSagaStateRepository;
import com.chaos.process.saga.SagaCoordinator;
import com.chaos.process.saga.SagaDefinition;
import com.chaos.process.saga.SagaStateRepository;
import com.chaos.process.saga.SagaStep;
import com.chaos.process.statemachine.StateMachineDefinition;
import com.chaos.process.statemachine.StateMachineEngine;
import com.chaos.process.support.InMemoryProcessStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 流程引擎自动装配测试。
 */
class ChaosProcessAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosProcessAutoConfiguration.class));

    @Test
    void shouldRegisterInMemoryStoreForDevelopmentByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosProcessProperties.class);
            assertThat(context).hasSingleBean(DefaultProcessEngine.class);
            assertThat(context).hasSingleBean(InMemoryProcessStore.class);
            assertThat(context).hasSingleBean(StateMachineEngine.class);
            assertThat(context).hasBean("chaosProcessOverdueTask");
        });
    }

    @Test
    void shouldRegisterRetentionTaskOnlyWhenEnabled() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean("chaosProcessRetentionTask"));
        contextRunner.withPropertyValues("chaos.process.retention.enabled=true", "chaos.process.retention.keep=30d",
                "chaos.process.retention.batch-size=100")
                .run(context -> {
                    assertThat(context).hasBean("chaosProcessRetentionTask");
                    ChaosProcessProperties.Retention retention =
                            context.getBean(ChaosProcessProperties.class).getRetention();
                    assertThat(retention.getKeep()).isEqualTo(Duration.ofDays(30));
                    assertThat(retention.getBatchSize()).isEqualTo(100);
                });
    }

    @Test
    void shouldBackOffForCustomProcessEngine() {
        contextRunner.withUserConfiguration(CustomEngineConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(ProcessEngine.class);
                    assertThat(context).doesNotHaveBean(DefaultProcessEngine.class);
                });
    }

    @Test
    void shouldAllowDisablingDefaultEngine() {
        contextRunner.withPropertyValues("chaos.process.engine=none")
                .run(context -> assertThat(context).doesNotHaveBean(ProcessEngine.class));
    }

    @Test
    void shouldSelectJdbcStoreWhenConfiguredAndJdbcIsAvailable() {
        contextRunner.withPropertyValues("chaos.process.engine=jdbc")
                .withBean(JdbcOperations.class, () -> mock(JdbcOperations.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .run(context -> assertThat(context).hasSingleBean(JdbcProcessStore.class)
                        .hasSingleBean(DefaultProcessEngine.class)
                        .doesNotHaveBean(InMemoryProcessStore.class));
    }

    @Test
    void shouldFailFastWithDiagnosticWhenJdbcEngineOrJdbcSagaStoreLacksJdbcOperations() {
        contextRunner.withPropertyValues("chaos.process.engine=jdbc")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.process.engine=jdbc")
                        .hasMessageContaining("JdbcOperations"));

        contextRunner.withPropertyValues("chaos.process.saga.store=jdbc")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.process.saga.store=jdbc")
                        .hasMessageContaining("JdbcOperations"));

        contextRunner
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration.class))
                .withPropertyValues("chaos.process.overdue.batch-size=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectInMemoryStoreInProduction() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("inMemoryProcessStore"));
    }

    @Test
    void shouldRegisterDefinitionBeansAndPublishSpringEvents() {
        contextRunner.withUserConfiguration(ApprovalConfiguration.class)
                .run(context -> {
                    ProcessEngine engine = context.getBean(ProcessEngine.class);
                    ProcessInstance instance = engine.start(new ProcessInstanceCommand("t1", "auto-approve", "DOC",
                            "D-1", null, Map.of(), "r-1", "alice"));

                    assertThat(instance.status()).isEqualTo(ProcessInstanceStatus.COMPLETED);
                    assertThat(context.getBean(ApprovalConfiguration.class).completed)
                            .containsExactly(instance.id());
                });
    }

    @Test
    void shouldConnectStateMachineEngineToGovernanceMetrics() {
        ChaosMetrics metrics = mock(ChaosMetrics.class);
        contextRunner.withBean(ChaosMetrics.class, () -> metrics)
                .run(context -> {
                    StateMachineDefinition<String, String, Void> definition =
                            StateMachineDefinition.<String, String, Void>builder()
                                    .transition("DRAFT", "SUBMIT", "PENDING")
                                    .build();

                    context.getBean(StateMachineEngine.class).fire(definition, "DRAFT", "SUBMIT", null);

                    verify(metrics).increment(
                            ChaosMeterNames.PROCESS_STATE_TRANSITIONS,
                            ChaosMeterNames.TAG_OUTCOME,
                            "completed");
                });
    }

    @Test
    void shouldNotPersistSagaByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(SagaCoordinator.class);
            assertThat(context).doesNotHaveBean(SagaStateRepository.class);
            assertThat(context).doesNotHaveBean("chaosSagaRecoveryTask");
        });
    }

    @Test
    void shouldEnableJdbcSagaStoreAndRecovery() {
        contextRunner.withPropertyValues("chaos.process.saga.store=jdbc")
                .withBean(JdbcOperations.class, () -> mock(JdbcOperations.class))
                .withUserConfiguration(SagaDefinitionConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(JdbcSagaStateRepository.class);
                    assertThat(context).hasBean("chaosSagaRecoveryTask");
                    assertThat(context).hasSingleBean(SagaCoordinator.class);
                });
    }

    @Test
    void shouldRejectUnpersistedSagaDefinitionInProductionAndSupportOpsEndpointOptIn() {
        contextRunner
                .withPropertyValues(
                        "chaos.process.engine=none",
                        "chaos.production-safety.production-mode=true")
                .withUserConfiguration(SagaDefinitionConfiguration.class)
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasMessageContaining("chaos.process.saga.store=none"));

        contextRunner
                .withPropertyValues("chaos.process.ops-endpoint.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(ProcessOpsEndpoint.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class SagaDefinitionConfiguration {

        @Bean
        SagaDefinition<String> checkoutSaga() {
            SagaStep<String> reserve = new SagaStep<>() {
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
            return new SagaDefinition<>("checkout", List.of(reserve), context -> context, data -> data);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ApprovalConfiguration {

        final List<String> completed = new ArrayList<>();

        @Bean
        ProcessDefinition autoApprove() {
            return new ProcessDefinition("auto-approve", 1, List.of(ProcessNode.start("start"), ProcessNode.end("done")),
                    List.of(new ProcessTransition("start", "START", "done")));
        }

        @EventListener
        void onCompleted(ProcessCompletedEvent event) {
            completed.add(event.instance().id());
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomEngineConfiguration {

        @Bean
        ProcessEngine processEngine() {
            return mock(ProcessEngine.class);
        }
    }
}
