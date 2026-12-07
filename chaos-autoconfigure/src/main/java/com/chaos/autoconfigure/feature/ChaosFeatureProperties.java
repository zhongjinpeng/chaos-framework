package com.chaos.autoconfigure.feature;

import com.chaos.core.feature.FeatureRule;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 功能开关配置。放在配置中心时修改或删除后即时生效（每次判断都读取最新规则）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.feature")
public class ChaosFeatureProperties {

    /**
     * 功能开关规则：功能名 → 规则（enabled、tenants、users、percentage）。未配置的功能视为关闭。
     */
    private volatile Map<String, FeatureRule> flags = new ConcurrentHashMap<>();

    public Map<String, FeatureRule> getFlags() {
        return flags;
    }

    public void setFlags(Map<String, FeatureRule> flags) {
        Map<String, FeatureRule> next = new ConcurrentHashMap<>();
        if (flags != null) {
            flags.forEach((key, value) -> {
                if (key != null && value != null) {
                    next.put(key, FeatureRule.copyOf(value));
                }
            });
        }
        this.flags = next;
    }
}
