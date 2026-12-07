package com.chaos.examples.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Gateway starter 示例应用入口。
 *
 * @author Michael
 * @since 1.0.0
 */
@SpringBootApplication
public class ExampleGatewayApplication {

    /**
     * 启动示例 Gateway 应用。
     */
    public static void main(String[] args) {
        SpringApplication.run(ExampleGatewayApplication.class, args);
    }
}
