package com.chaos.autoconfigure.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.core.lock.DistributedLock;
import com.chaos.service.job.DistributedJobRunner;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

/**
 * 定时任务自动装配测试。
 */
class ChaosJobAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosJobAutoConfiguration.class));

    /**
     * 默认开启调度并注册任务执行器。
     */
    @Test
    void shouldRegisterRunnerAndEnableScheduling() {
        contextRunner.withBean(DistributedLock.class, () -> mock(DistributedLock.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(DistributedJobRunner.class);
                    assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class);
                });
    }

    /**
     * 可以只关闭 Spring 调度，保留任务执行器。
     */
    @Test
    void shouldAllowDisablingScheduling() {
        contextRunner.withPropertyValues("chaos.job.scheduling-enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(DistributedJobRunner.class);
                    assertThat(context).doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class);
                });
    }

    /**
     * 生产模式下无分布式锁的执行器被业务 Bean 使用时阻断启动；未被使用、已放行或有锁时不受影响。
     */
    @Test
    void shouldRejectLocalRunnerInProductionOnlyWhenUsed() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasNotFailed());
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .withBean("orderJobs", JobUser.class)
                .run(context -> assertThat(context).getFailure()
                        .hasMessageContaining("local-job-runner")
                        .hasMessageContaining("orderJobs"));
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true",
                        "chaos.production-safety.allowed-unsafe-defaults=local-job-runner")
                .withBean("orderJobs", JobUser.class)
                .run(context -> assertThat(context).hasNotFailed());
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .withBean(DistributedLock.class, () -> mock(DistributedLock.class))
                .withBean("orderJobs", JobUser.class)
                .run(context -> assertThat(context).hasNotFailed());
        contextRunner.withBean("orderJobs", JobUser.class)
                .run(context -> assertThat(context).hasNotFailed());
    }

    /**
     * 注入任务执行器的业务 Bean。
     */
    static class JobUser {

        JobUser(DistributedJobRunner runner) {
            assertThat(runner).isNotNull();
        }
    }

    /**
     * 总开关关闭时不注册任何 Bean。
     */
    @Test
    void shouldBackOffWhenDisabled() {
        contextRunner.withPropertyValues("chaos.job.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(DistributedJobRunner.class));
    }

    /**
     * {@code @Scheduled} 每次触发自动分配独立 traceId 并在 finally 清理全部已注册上下文，杜绝跨轮次污染租户上下文。
     */
    @Test
    void shouldAssignFreshTraceIdAndClearPollutedContextAfterEachScheduledTick() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ChaosJobAutoConfiguration.class,
                        org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration.class))
                .withPropertyValues(
                        "spring.application.name=job-demo",
                        "spring.task.scheduling.pool.size=1")
                .run(context -> {
                    org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler scheduler =
                            context.getBean(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class);

                    java.util.List<String> observedTenantsAtEntry = new java.util.concurrent.CopyOnWriteArrayList<>();
                    java.util.List<String> observedTraceIds = new java.util.concurrent.CopyOnWriteArrayList<>();
                    java.util.concurrent.CountDownLatch twoTicks = new java.util.concurrent.CountDownLatch(2);

                    java.util.concurrent.ScheduledFuture<?> future = scheduler.scheduleWithFixedDelay(() -> {
                        observedTenantsAtEntry.add(com.chaos.core.context.RequestContext.tenantId());
                        observedTraceIds.add(com.chaos.trace.TraceContext.traceId());
                        // 故意在任务内污染租户上下文且不手工清理
                        com.chaos.core.context.RequestContext.setTenantId("polluted-tenant");
                        twoTicks.countDown();
                    }, java.time.Duration.ofMillis(10));
                    try {
                        assertThat(twoTicks.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    } finally {
                        future.cancel(false);
                    }

                    assertThat(observedTenantsAtEntry).hasSizeGreaterThanOrEqualTo(2)
                            .allMatch(String::isEmpty);
                    assertThat(observedTraceIds).hasSizeGreaterThanOrEqualTo(2)
                            .allMatch(id -> !id.isBlank());
                    assertThat(observedTraceIds.get(0)).isNotEqualTo(observedTraceIds.get(1));
                });
    }
}
