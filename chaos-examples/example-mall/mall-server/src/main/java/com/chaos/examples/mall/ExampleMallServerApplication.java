package com.chaos.examples.mall;

import com.chaos.examples.order.api.client.OrderApiClient;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 商城聚合服务启动入口。
 *
 * <p>位于根包 {@code com.chaos.examples.mall}，自动扫描同一服务内的 {@code mall-inventory}、
 * {@code mall-promotion}、{@code mall-checkout} 三个业务子模块，并通过 {@link EnableFeignClients}
 * 注册外部订单服务的公开契约 {@link OrderApiClient}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@SpringBootApplication
@EnableFeignClients(clients = OrderApiClient.class)
public class ExampleMallServerApplication {

    /**
     * 启动商城服务。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(ExampleMallServerApplication.class, args);
    }
}
