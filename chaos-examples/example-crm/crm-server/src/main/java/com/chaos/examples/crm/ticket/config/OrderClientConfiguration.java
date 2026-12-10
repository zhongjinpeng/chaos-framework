package com.chaos.examples.crm.ticket.config;

import com.chaos.examples.crm.ticket.client.OrderRemoteClient;
import com.chaos.examples.crm.ticket.client.impl.RestOrderRemoteClientImpl;
import com.chaos.examples.order.api.client.OrderHttpApi;
import com.chaos.http.client.ServiceRestClients;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 售后工单业务包调用 {@code order-service} 的远程客户端装配。
 *
 * <p>{@code example.order-client.type=feign}（默认）时由 {@code FeignOrderRemoteClientImpl} 组件提供
 * {@link OrderRemoteClient}；{@code http-exchange} 时由本类基于订单服务公开契约 {@link OrderHttpApi}
 * 创建 {@code ServiceRestClients} 代理。两种方式共用 {@code order-api} 发布的唯一 HTTP 契约。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Configuration(proxyBeanMethods = false)
public class OrderClientConfiguration {

    /**
     * 注册基于 {@code @HttpExchange} 的远程订单核验实现。
     *
     * <p>目标地址读取 {@code example.order-client.base-url}（默认 {@code http://localhost:8081}）。</p>
     *
     * @param serviceRestClients 框架受治理的 {@code @HttpExchange} 代理工厂
     * @param environment Spring 环境
     * @return RestClient 远程订单核验实现
     */
    @Bean
    @ConditionalOnProperty(name = "example.order-client.type", havingValue = "http-exchange")
    public OrderRemoteClient restOrderRemoteClient(ServiceRestClients serviceRestClients, Environment environment) {
        String baseUrl = environment.getProperty("example.order-client.base-url", "http://localhost:8081");
        return new RestOrderRemoteClientImpl(serviceRestClients.createProxy(OrderHttpApi.class, baseUrl, 1500, 3000));
    }
}
