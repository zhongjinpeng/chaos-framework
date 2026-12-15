package com.chaos.autoconfigure.web.reactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.web.reactive.security.ReactiveApiSignatureWebFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;

/**
 * WebFlux 幂等回放与开放 API 签名装配测试。
 */
class ReactiveGovernanceParityTest {

    private final ReactiveWebApplicationContextRunner runner = new ReactiveWebApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("org.springframework.cloud.gateway"))
            .withConfiguration(AutoConfigurations.of(ChaosWebReactiveAutoConfiguration.class))
            // 2.0.0 起 chaos.security.enabled 默认开启，未配置 JWK 的用例显式关闭资源服务器鉴权
            .withPropertyValues("chaos.security.enabled=false");

    @Test
    void shouldStayOffByDefault() {
        runner.run(context -> assertThat(context).doesNotHaveBean(IdempotentRecordStore.class)
                .doesNotHaveBean(ReactiveApiSignatureWebFilter.class));
    }

    @Test
    void shouldEnableByConfigurationAndBlockInMemoryStoresInProduction() {
        ReactiveWebApplicationContextRunner enabled = runner.withPropertyValues(
                "chaos.web.idempotent.replay.enabled=true",
                "chaos.security.api-signature.enabled=true",
                "chaos.security.api-signature.clients[0].app-key=partner",
                "chaos.security.api-signature.clients[0].secret=s3cret");
        enabled.run(context -> assertThat(context).hasSingleBean(IdempotentRecordStore.class)
                .hasSingleBean(ReactiveApiSignatureWebFilter.class));
        enabled.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasMessageContaining("InMemoryNonceStore")
                        .hasMessageContaining("InMemoryIdempotentRecordStore"));
    }
}
