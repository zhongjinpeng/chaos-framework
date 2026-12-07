package com.chaos.autoconfigure.feature;

import com.chaos.core.feature.FeatureFlags;
import com.chaos.core.feature.FeatureRule;
import com.chaos.core.feature.RuleBasedFeatureFlags;
import java.util.Map;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;

/**
 * 功能开关自动装配。规则来自 {@code chaos.feature.flags}；规则存放在数据库等其他来源时，注册自己的 {@link FeatureFlags} Bean。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration
@ConditionalOnClass(name = "com.chaos.core.feature.FeatureFlags")
@EnableConfigurationProperties(ChaosFeatureProperties.class)
public class ChaosFeatureAutoConfiguration {

    /**
     * 注册基于配置的功能开关。每次判断读取属性对象的当前值，配置中心刷新属性后即时生效。
     */
    @Bean
    @ConditionalOnMissingBean
    public FeatureFlags featureFlags(ChaosFeatureProperties properties) {
        return new RuleBasedFeatureFlags(properties::getFlags);
    }

    /**
     * 配置中心动态刷新支持：Spring Boot 默认的 {@code MapBinder} 在原位重绑时只做 {@code putAll}，
     * 无法移除已删除的开关项。这里在 {@code EnvironmentChangeEvent} 最后阶段从 {@link Environment}
     * 全量重绑生成新快照并原子替换，确保删除或清空开关立即生效。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.cloud.context.environment.EnvironmentChangeEvent")
    static class DynamicRefreshConfiguration {

        private final Environment environment;

        private final ChaosFeatureProperties properties;

        DynamicRefreshConfiguration(Environment environment, ChaosFeatureProperties properties) {
            this.environment = environment;
            this.properties = properties;
        }

        @EventListener(EnvironmentChangeEvent.class)
        @Order(Ordered.LOWEST_PRECEDENCE)
        public void onEnvironmentChange(EnvironmentChangeEvent event) {
            boolean touchesFeatures = event.getKeys() == null
                    || event.getKeys().isEmpty()
                    || event.getKeys().stream().anyMatch(key -> key.startsWith("chaos.feature"));
            if (!touchesFeatures) {
                return;
            }
            Map<String, FeatureRule> rebound = Binder.get(environment)
                    .bind("chaos.feature.flags", Bindable.mapOf(String.class, FeatureRule.class))
                    .orElseGet(Map::of);
            properties.setFlags(rebound);
        }
    }
}
