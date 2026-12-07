package com.chaos.mq.kafka;

import java.util.function.Supplier;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;

/**
 * 为 {@link ConcurrentKafkaListenerContainerFactory} 自动装配上下文还原/幂等拦截器与错误处理器。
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
            }
            CommonErrorHandler errorHandler =
                    errorHandlerSupplier == null ? null : errorHandlerSupplier.get();
            if (errorHandler != null) {
                factory.setCommonErrorHandler(errorHandler);
            }
        }
        return bean;
    }
}
