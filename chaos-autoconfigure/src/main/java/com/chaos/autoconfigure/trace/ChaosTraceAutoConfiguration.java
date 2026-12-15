package com.chaos.autoconfigure.trace;

import com.chaos.trace.TraceContext;
import com.chaos.trace.context.TraceContextTaskDecorator;
import java.lang.reflect.Field;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.ReflectionUtils;

/**
 * Trace 异步线程池上下文透传自动装配。
 *
 * <p>将 {@link TraceContextTaskDecorator} 下沉至基础追踪层：无论业务服务是否引入 {@code chaos-service}，
 * 只要存在 {@code chaos-trace} 与 Spring 异步任务抽象即自动注册全局 {@link TaskDecorator}，
 * 并通过 {@link BeanPostProcessor} 为容器中所有未显式设置 {@code taskDecorator} 的自定义
 * {@link ThreadPoolTaskExecutor} 自动补齐上下文透传装饰器。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(beforeName = "org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration")
@ConditionalOnClass({TraceContext.class, TraceContextTaskDecorator.class, TaskDecorator.class})
public class ChaosTraceAutoConfiguration {

    /**
     * 注册默认异步上下文传播装饰器。
     */
    @Bean
    @ConditionalOnMissingBean(TaskDecorator.class)
    public TaskDecorator traceContextTaskDecorator() {
        return new TraceContextTaskDecorator();
    }

    /**
     * 为未显式指定 {@code taskDecorator} 的自定义 {@link ThreadPoolTaskExecutor} 自动挂载容器中的 {@link TaskDecorator}。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ThreadPoolTaskExecutor.class)
    static class TaskExecutorDecorationConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "chaosThreadPoolTaskExecutorDecoratorPostProcessor")
        static BeanPostProcessor chaosThreadPoolTaskExecutorDecoratorPostProcessor(
                ObjectProvider<TaskDecorator> taskDecoratorProvider) {
            return new ThreadPoolTaskExecutorDecoratorPostProcessor(taskDecoratorProvider);
        }
    }

    private static final class ThreadPoolTaskExecutorDecoratorPostProcessor implements BeanPostProcessor {

        private static final Field TASK_DECORATOR_FIELD = findField("taskDecorator");
        private static final Field THREAD_POOL_EXECUTOR_FIELD = findField("threadPoolExecutor");

        private final ObjectProvider<TaskDecorator> taskDecoratorProvider;

        private ThreadPoolTaskExecutorDecoratorPostProcessor(ObjectProvider<TaskDecorator> taskDecoratorProvider) {
            this.taskDecoratorProvider = taskDecoratorProvider;
        }

        @Override
        public Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
            if (!(bean instanceof ThreadPoolTaskExecutor executor) || TASK_DECORATOR_FIELD == null) {
                return bean;
            }
            Object existingDecorator = ReflectionUtils.getField(TASK_DECORATOR_FIELD, executor);
            if (existingDecorator != null) {
                return bean;
            }
            TaskDecorator decorator = taskDecoratorProvider.getIfUnique();
            if (decorator == null) {
                return bean;
            }
            executor.setTaskDecorator(decorator);
            // 若用户在 @Bean 方法内提前手动调用了 initialize()，底层 ThreadPoolExecutor 已按无装饰器创建，需在启动期重建。
            if (THREAD_POOL_EXECUTOR_FIELD != null
                    && ReflectionUtils.getField(THREAD_POOL_EXECUTOR_FIELD, executor) != null) {
                executor.shutdown();
                executor.initialize();
            }
            return bean;
        }

        private static Field findField(String name) {
            Field field = ReflectionUtils.findField(ThreadPoolTaskExecutor.class, name);
            if (field != null) {
                ReflectionUtils.makeAccessible(field);
            }
            return field;
        }
    }
}
