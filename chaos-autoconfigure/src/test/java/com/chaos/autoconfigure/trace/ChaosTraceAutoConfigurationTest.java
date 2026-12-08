package com.chaos.autoconfigure.trace;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContext;
import com.chaos.trace.TraceContext;
import com.chaos.trace.context.TraceContextTaskDecorator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * {@link ChaosTraceAutoConfiguration} 单元测试。
 */
class ChaosTraceAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosTraceAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        TraceContext.clear();
        RequestContext.clear();
    }

    @Test
    void shouldRegisterDefaultTaskDecoratorAndAutoDecorateCustomThreadPoolTaskExecutors() {
        contextRunner.withUserConfiguration(CustomExecutorsConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(TaskDecorator.class);
                    assertThat(context.getBean(TaskDecorator.class)).isInstanceOf(TraceContextTaskDecorator.class);

                    TraceContext.start("11111111111111111111111111111111", "2222222222222222", "t-async", "u-async", "app");

                    // 1. 未设置 taskDecorator 的自定义 ThreadPoolTaskExecutor 自动获得上下文透传
                    ThreadPoolTaskExecutor plainExecutor =
                            context.getBean("plainCustomExecutor", ThreadPoolTaskExecutor.class);
                    AtomicReference<String> plainTrace = new AtomicReference<>();
                    AtomicReference<String> plainTenant = new AtomicReference<>();
                    CompletableFuture.runAsync(() -> {
                        plainTrace.set(TraceContext.traceId());
                        plainTenant.set(RequestContext.tenantId());
                    }, plainExecutor).get(5, TimeUnit.SECONDS);
                    assertThat(plainTrace.get()).isEqualTo("11111111111111111111111111111111");
                    assertThat(plainTenant.get()).isEqualTo("t-async");

                    // 2. 用户在 @Bean 中提前调用了 initialize() 的执行器同样能自动补齐装饰器
                    ThreadPoolTaskExecutor preInitExecutor =
                            context.getBean("preInitializedExecutor", ThreadPoolTaskExecutor.class);
                    AtomicReference<String> preInitTrace = new AtomicReference<>();
                    CompletableFuture.runAsync(() -> preInitTrace.set(TraceContext.traceId()), preInitExecutor)
                            .get(5, TimeUnit.SECONDS);
                    assertThat(preInitTrace.get()).isEqualTo("11111111111111111111111111111111");

                    // 3. 已显式设置自定义 taskDecorator 的执行器保持原有装饰器不被覆盖
                    ThreadPoolTaskExecutor explicitExecutor =
                            context.getBean("explicitDecoratedExecutor", ThreadPoolTaskExecutor.class);
                    CustomExecutorsConfiguration cfg = context.getBean(CustomExecutorsConfiguration.class);
                    CompletableFuture.runAsync(() -> {}, explicitExecutor).get(5, TimeUnit.SECONDS);
                    assertThat(cfg.customDecoratorInvoked.get()).isTrue();
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomExecutorsConfiguration {

        final AtomicBoolean customDecoratorInvoked = new AtomicBoolean();

        @Bean
        ThreadPoolTaskExecutor plainCustomExecutor() {
            ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(1);
            executor.setThreadNamePrefix("plain-exec-");
            return executor;
        }

        @Bean
        ThreadPoolTaskExecutor preInitializedExecutor() {
            ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(1);
            executor.setThreadNamePrefix("preinit-exec-");
            executor.initialize();
            return executor;
        }

        @Bean
        ThreadPoolTaskExecutor explicitDecoratedExecutor() {
            ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(1);
            executor.setThreadNamePrefix("explicit-exec-");
            executor.setTaskDecorator(runnable -> () -> {
                customDecoratorInvoked.set(true);
                runnable.run();
            });
            return executor;
        }
    }
}
