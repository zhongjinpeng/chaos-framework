package com.chaos.autoconfigure.job;

import com.chaos.core.context.ContextPropagation;
import com.chaos.core.lock.DistributedLock;
import com.chaos.service.job.DistributedJobRunner;
import com.chaos.trace.TraceContext;
import java.lang.reflect.Field;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ReflectionUtils;

/**
 * 定时任务自动装配。
 *
 * <p>仅开启 {@code @EnableScheduling} 无法解决多实例重复执行，且直接编写 {@code @Scheduled} 方法时若遗漏清理
 * {@code RequestContext} / {@code TenantContext}，复用的调度线程会污染后续定时任务。本装配同时注册
 * {@link DistributedJobRunner} 与调度器任务边界隔离装饰器（{@link ThreadPoolTaskSchedulerCustomizer} +
 * {@link BeanPostProcessor}），确保每次 {@code @Scheduled} 触发时自动分配独立 {@code traceId} 并在
 * {@code finally} 中执行 {@link ContextPropagation#clearAll()}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
        beforeName = "org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration"
)
@ConditionalOnClass(
        value = ScheduledAnnotationBeanPostProcessor.class,
        name = {"com.chaos.service.job.DistributedJobRunner", "com.chaos.trace.TraceContext"}
)
@ConditionalOnProperty(prefix = "chaos.job", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ChaosJobProperties.class)
public class ChaosJobAutoConfiguration {

    /**
     * 注册分布式任务执行器；没有 {@link DistributedLock} 时本地执行并告警。
     */
    @Bean
    @ConditionalOnMissingBean
    public DistributedJobRunner distributedJobRunner(
            ObjectProvider<DistributedLock> distributedLock,
            ChaosJobProperties properties,
            @Value("${spring.application.name:application}") String appName) {
        return new DistributedJobRunner(
                distributedLock.getIfUnique(),
                properties.getLock().getKeyPrefix(),
                properties.getLock().getLeaseTime(),
                appName,
                properties.getLock().getMinHoldTime());
    }

    /**
     * 为 Spring Boot {@link ThreadPoolTaskScheduler} 注册上下文边界保护定制器：
     * 每次调度触发若当前无 {@code traceId} 则开启新 {@code TraceContext} 作用域，并在 {@code finally} 中调用
     * {@link ContextPropagation#clearAll()} 彻底清理租户/用户/数据源等线程本地状态。
     */
    @Bean
    @ConditionalOnClass({ThreadPoolTaskSchedulerCustomizer.class, ThreadPoolTaskScheduler.class})
    @ConditionalOnMissingBean(name = "chaosScheduledContextTaskSchedulerCustomizer")
    public ThreadPoolTaskSchedulerCustomizer chaosScheduledContextTaskSchedulerCustomizer(
            @Value("${spring.application.name:application}") String appName) {
        return taskScheduler -> applyScheduledContextDecorator(taskScheduler, appName);
    }

    /**
     * 为绕过 {@code ThreadPoolTaskSchedulerBuilder} 直接声明的自定义 {@link ThreadPoolTaskScheduler} Bean
     * 同样挂载调度线程上下文清理保护。
     */
    @Bean
    @ConditionalOnClass(ThreadPoolTaskScheduler.class)
    @ConditionalOnMissingBean(name = "chaosScheduledContextSchedulerPostProcessor")
    public static BeanPostProcessor chaosScheduledContextSchedulerPostProcessor(
            @Value("${spring.application.name:application}") String appName) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
                if (bean instanceof ThreadPoolTaskScheduler scheduler) {
                    applyScheduledContextDecorator(scheduler, appName);
                }
                return bean;
            }
        };
    }

    /**
     * 开启 Spring 调度。
     */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(prefix = "chaos.job", name = "scheduling-enabled", havingValue = "true", matchIfMissing = true)
    static class SchedulingConfiguration {
    }

    static void applyScheduledContextDecorator(ThreadPoolTaskScheduler scheduler, String appName) {
        Field decoratorField = ReflectionUtils.findField(ThreadPoolTaskScheduler.class, "taskDecorator");
        TaskDecorator existing = null;
        if (decoratorField != null) {
            ReflectionUtils.makeAccessible(decoratorField);
            Object current = ReflectionUtils.getField(decoratorField, scheduler);
            if (current instanceof ScheduledContextTaskDecorator) {
                return;
            }
            if (current instanceof TaskDecorator taskDecorator) {
                existing = taskDecorator;
            }
        }
        scheduler.setTaskDecorator(new ScheduledContextTaskDecorator(appName, existing));
    }

    private static final class ScheduledContextTaskDecorator implements TaskDecorator {

        private final String appName;
        private final TaskDecorator delegate;

        private ScheduledContextTaskDecorator(String appName, TaskDecorator delegate) {
            this.appName = appName == null ? "application" : appName;
            this.delegate = delegate;
        }

        @Override
        public Runnable decorate(Runnable runnable) {
            Runnable target = delegate != null ? delegate.decorate(runnable) : runnable;
            return () -> {
                TraceContext.Scope scope = null;
                if (TraceContext.traceId().isBlank()) {
                    scope = TraceContext.restore(TraceContext.capture());
                    TraceContext.start(null, null, null, null, appName);
                }
                try {
                    target.run();
                } finally {
                    if (scope != null) {
                        scope.close();
                    }
                    ContextPropagation.clearAll();
                }
            };
        }
    }
}
