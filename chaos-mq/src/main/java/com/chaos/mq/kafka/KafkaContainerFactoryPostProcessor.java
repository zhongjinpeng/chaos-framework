package com.chaos.mq.kafka;

import java.util.function.Supplier;
import org.springframework.beans.BeansException;
import org.springframework.beans.DirectFieldAccessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.ContainerCustomizer;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;

/**
 * 为 {@link ConcurrentKafkaListenerContainerFactory} 自动装配上下文还原/幂等拦截器与错误处理器。
 *
 * <p>挂载拦截器的同时把容器的 {@code interceptBeforeTx} 设为 {@code false}：Spring Kafka 默认在容器配置了事务管理器
 * （Kafka 事务）时于事务外"提前"调用 {@code RecordInterceptor#intercept}，那条路径没有异常处理，拦截器抛出的
 * {@code MessageRetryLaterException}、Redis 异常会绕过错误处理器 / {@code AfterRollbackProcessor}，
 * 本次 poll 中这条及之后的消息不再处理、位移却继续前进。改为在事务内、监听器调用路径上拦截后，异常按正常的回滚与重投处理。
 * 没有事务管理器时两种设置行为相同。工厂上已有的 {@code ContainerCustomizer} 会先执行。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class KafkaContainerFactoryPostProcessor implements BeanPostProcessor {

    private final Supplier<ChaosKafkaRecordInterceptor<Object, Object>> interceptorSupplier;

    private final Supplier<CommonErrorHandler> errorHandlerSupplier;

    /**
     * 创建容器工厂后置处理器。
     *
     * @param interceptorSupplier 拦截器延迟提供器
     * @param errorHandlerSupplier 错误处理器延迟提供器
     */
    public KafkaContainerFactoryPostProcessor(
            Supplier<ChaosKafkaRecordInterceptor<Object, Object>> interceptorSupplier,
            Supplier<CommonErrorHandler> errorHandlerSupplier) {
        this.interceptorSupplier = interceptorSupplier;
        this.errorHandlerSupplier = errorHandlerSupplier;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof ConcurrentKafkaListenerContainerFactory factory) {
            ChaosKafkaRecordInterceptor<Object, Object> interceptor =
                    interceptorSupplier == null ? null : interceptorSupplier.get();
            if (interceptor != null) {
                factory.setRecordInterceptor(interceptor);
                interceptInsideTransaction(factory);
            }
            CommonErrorHandler errorHandler =
                    errorHandlerSupplier == null ? null : errorHandlerSupplier.get();
            if (errorHandler != null) {
                factory.setCommonErrorHandler(errorHandler);
            }
        }
        return bean;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void interceptInsideTransaction(ConcurrentKafkaListenerContainerFactory factory) {
        // 工厂没有公开读取已有定制器的方法（Spring Boot 会把 ContainerCustomizer Bean 设进来），读取后组合，避免覆盖业务定制。
        Object existing = new DirectFieldAccessor(factory).getPropertyValue("containerCustomizer");
        if (existing instanceof InterceptInsideTransaction) {
            return;
        }
        ContainerCustomizer delegate = existing instanceof ContainerCustomizer customizer ? customizer : null;
        factory.setContainerCustomizer(new InterceptInsideTransaction(delegate));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private record InterceptInsideTransaction(ContainerCustomizer delegate)
            implements ContainerCustomizer<Object, Object, ConcurrentMessageListenerContainer<Object, Object>> {

        @Override
        public void configure(ConcurrentMessageListenerContainer<Object, Object> container) {
            if (delegate != null) {
                delegate.configure(container);
            }
            container.setInterceptBeforeTx(false);
        }
    }
}
