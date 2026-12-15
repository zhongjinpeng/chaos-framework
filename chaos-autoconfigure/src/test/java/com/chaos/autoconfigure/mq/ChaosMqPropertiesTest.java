package com.chaos.autoconfigure.mq;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * MQ 配置属性测试。
 */
class ChaosMqPropertiesTest {

    /**
     * outbox 配置被设置为 null 时应恢复默认对象，避免自动装配阶段 NPE。
     */
    @Test
    void shouldRestoreDefaultOutboxWhenSetToNull() {
        ChaosMqProperties properties = new ChaosMqProperties();

        properties.setOutbox(null);

        assertThat(properties.getOutbox()).isNotNull();
        assertThat(properties.getOutbox().getTableName()).isEqualTo("chaos_mq_outbox");
        assertThat(properties.getOutbox().getClaimTimeout()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.getOutbox().getClaimStrategy()).isEqualTo(ChaosMqProperties.ClaimStrategy.AUTO);
        assertThat(properties.getOutbox().isStrictOrdering()).isTrue();

        properties.getOutbox().setOpsEndpoint(null);
        assertThat(properties.getOutbox().getOpsEndpoint()).isNotNull();
        assertThat(properties.getOutbox().getOpsEndpoint().isEnabled()).isFalse();

        properties.getConsumer().setKafkaErrorHandler(null);
        assertThat(properties.getConsumer().getKafkaErrorHandler()).isNotNull();
        assertThat(properties.getConsumer().isKafkaAutoWrap()).isTrue();
    }
}
