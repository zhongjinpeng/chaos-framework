package com.chaos.examples.mall.checkout.infrastructure.config;

import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.application.saga.CheckoutSaga;
import com.chaos.examples.mall.checkout.application.saga.CheckoutSagaContext;
import com.chaos.examples.mall.inventory.facade.InventoryFacade;
import com.chaos.process.saga.SagaDefinition;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 结算 Saga 装配：把 {@link CheckoutSaga} 注册为 Bean。
 *
 * <p>框架自动装配的 {@code SagaCoordinator} 会收集容器中全部 {@link SagaDefinition}：
 * {@code chaos.process.saga.store=jdbc} 时据此恢复崩溃中断的实例，因此定义必须是 Bean，不能在业务代码里临时创建。
 * 上下文用 JSON 编码保存。</p>
 *
 * @author Michael
 * @since 3.0.0
 */
@Configuration(proxyBeanMethods = false)
public class CheckoutSagaConfiguration {

    /**
     * 注册结算 Saga 定义。
     *
     * @param inventoryFacade 库存门面
     * @param orderRemotePort 远程订单端口
     * @param objectMapper JSON 编解码
     * @return Saga 定义
     */
    @Bean
    public SagaDefinition<CheckoutSagaContext> checkoutSagaDefinition(
            InventoryFacade inventoryFacade, OrderRemotePort orderRemotePort, ObjectMapper objectMapper) {
        return CheckoutSaga.definition(inventoryFacade, orderRemotePort,
                context -> {
                    try {
                        return objectMapper.writeValueAsString(context);
                    } catch (JsonProcessingException ex) {
                        throw new IllegalStateException("Cannot encode checkout saga context", ex);
                    }
                },
                json -> {
                    try {
                        return objectMapper.readValue(json, CheckoutSagaContext.class);
                    } catch (JsonProcessingException ex) {
                        throw new IllegalStateException("Cannot decode checkout saga context", ex);
                    }
                });
    }
}
