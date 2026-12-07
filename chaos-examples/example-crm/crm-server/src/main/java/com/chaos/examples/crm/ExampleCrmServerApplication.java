package com.chaos.examples.crm;

import com.chaos.examples.order.api.client.OrderApiClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * CRM 客户与售后工单聚合服务启动入口（LAYERED 传统四层架构多模块示例）。
 *
 * <p>位于根包 {@code com.chaos.examples.crm}，自动扫描同一服务内的 {@code crm-customer}、
 * {@code crm-points}、{@code crm-ticket} 三个业务子模块，并通过 {@link EnableFeignClients}
 * 注册外部订单服务的公开契约 {@link OrderApiClient}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@SpringBootApplication
@MapperScan("com.chaos.examples.crm.**.mapper")
@EnableFeignClients(clients = OrderApiClient.class)
public class ExampleCrmServerApplication {

    /**
     * 启动 CRM 服务。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(ExampleCrmServerApplication.class, args);
    }
}
