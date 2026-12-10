package com.chaos.examples.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@code example-gateway} 网关启动、多服务路由与安全边界集成测试。
 *
 * @author Michael
 * @since 1.0.0
 */
@SpringBootTest(
        classes = ExampleGatewayApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class ExampleGatewayApplicationTest {

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private TenantStatusProvider tenantStatusProvider;

    @Test
    void shouldBootGatewayAllowHealthAndRejectUnauthenticatedApiRequests() {
        assertThat(tenantStatusProvider.get("tenant-a").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenantStatusProvider.get("tenant-frozen").status()).isEqualTo(TenantStatus.FROZEN);
        assertThat(tenantStatusProvider.get("tenant-missing").status()).isEqualTo(TenantStatus.UNKNOWN);

        webTestClient.get()
                .uri("/actuator/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP");

        webTestClient.get()
                .uri("/api/orders/detail?orderNo=1")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.code").isNotEmpty();

        webTestClient.post()
                .uri("/api/mall/checkouts/submit")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.code").isNotEmpty();

        webTestClient.get()
                .uri("/api/crm/customers/detail?customerId=1")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.code").isNotEmpty();

        ExampleGatewayApplication.main(new String[] {
                "--spring.main.web-application-type=none",
                "--spring.main.banner-mode=off",
                "--spring.cloud.gateway.enabled=false",
                "--spring.cloud.gateway.server.webflux.enabled=false",
                "--chaos.gateway.enabled=false"
        });
    }
}
