package com.chaos.web.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Web 配置属性测试。
 */
class ChaosWebPropertiesTest {

    /**
     * 嵌套配置被设置为 null 时应恢复默认对象，且新增的灰度、推送、限流与幂等配置具备预期默认值。
     */
    @Test
    void shouldRestoreDefaultNestedPropertiesWhenSetToNull() {
        ChaosWebProperties properties = new ChaosWebProperties();

        assertThat(properties.isRequestTimingEnabled()).isTrue();
        assertThat(properties.xssProcessingEnabled()).isFalse();
        assertThat(properties.getForwarding().isTrustIdentityHeaders()).isFalse();
        assertThat(properties.getForwarding().isTrustGrayHeader()).isFalse();
        assertThat(properties.getForwarding().getTrustedProxies()).isEmpty();
        // 限流组件故障时默认拒绝请求，放行需要显式配置
        assertThat(properties.getRateLimit().isFailOpen()).isFalse();
        assertThat(properties.getIdempotent().isIncludePayloadDigest()).isFalse();
        assertThat(properties.getPush().getMaxTotalConnections()).isEqualTo(10_000);
        assertThat(properties.getPush().getTicketTtl()).isEqualTo(Duration.ofSeconds(30));

        properties.setRateLimit(null);
        properties.setIdempotent(null);
        properties.setForwarding(null);
        properties.setPush(null);

        assertThat(properties.getRateLimit()).isNotNull();
        assertThat(properties.getRateLimit().getMaxLocalKeys()).isEqualTo(10_000);
        assertThat(properties.getIdempotent()).isNotNull();
        assertThat(properties.getIdempotent().getMaxLocalKeys()).isEqualTo(10_000);
        assertThat(properties.getForwarding()).isNotNull();
        assertThat(properties.getPush()).isNotNull();

        properties.getPush().setTicketTtl(null);
        properties.getPush().setConnectionTimeout(null);
        properties.getPush().setHeartbeatInterval(null);
        properties.getIdempotent().setTtl(null);
        assertThat(properties.getPush().getTicketTtl()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.getPush().getConnectionTimeout()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.getPush().getHeartbeatInterval()).isEqualTo(Duration.ofSeconds(25));
        assertThat(properties.getIdempotent().getTtl()).isEqualTo(Duration.ofMinutes(5));
    }
}
