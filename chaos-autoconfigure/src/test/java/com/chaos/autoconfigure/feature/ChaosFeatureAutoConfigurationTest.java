package com.chaos.autoconfigure.feature;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.feature.FeatureFlags;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 功能开关自动装配测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosFeatureAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosFeatureAutoConfiguration.class));

    @Test
    void shouldBindRulesFromConfiguration() {
        contextRunner.withPropertyValues(
                        "chaos.feature.flags.new-checkout.enabled=true",
                        "chaos.feature.flags.new-checkout.tenants=tenant-a")
                .run(context -> {
                    FeatureFlags featureFlags = context.getBean(FeatureFlags.class);
                    assertThat(featureFlags.enabled("new-checkout", "tenant-a", "u1")).isTrue();
                    assertThat(featureFlags.enabled("new-checkout", "tenant-b", "u1")).isFalse();
                    assertThat(featureFlags.enabled("unknown", "tenant-a", "u1")).isFalse();
                });
    }

    @Test
    void shouldReflectPropertyChangesWithoutRestart() {
        contextRunner.withPropertyValues("chaos.feature.flags.new-checkout.enabled=true")
                .run(context -> {
                    FeatureFlags featureFlags = context.getBean(FeatureFlags.class);
                    assertThat(featureFlags.enabled("new-checkout", "t", "u")).isTrue();

                    // 模拟配置中心刷新：属性对象被重新绑定。
                    context.getBean(ChaosFeatureProperties.class).getFlags().get("new-checkout").setEnabled(false);

                    assertThat(featureFlags.enabled("new-checkout", "t", "u")).isFalse();
                });
    }
}
