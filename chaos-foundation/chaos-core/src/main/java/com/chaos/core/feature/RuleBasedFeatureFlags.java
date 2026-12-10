package com.chaos.core.feature;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.zip.CRC32;

/**
 * 基于 {@link FeatureRule} 的功能开关。每次判断都从 {@code rules} 读取最新规则，配合配置中心刷新可动态调整。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RuleBasedFeatureFlags implements FeatureFlags {

    private final Supplier<Map<String, FeatureRule>> rules;

    /**
     * 创建功能开关。
     *
     * @param rules 规则来源，功能名 → 规则
     */
    public RuleBasedFeatureFlags(Supplier<Map<String, FeatureRule>> rules) {
        this.rules = Objects.requireNonNull(rules, "rules must not be null");
    }

    @Override
    public boolean enabled(String feature, String tenantId, String userId) {
        FeatureRule rule = rules.get().get(feature);
        if (rule == null || !rule.isEnabled()) {
            return false;
        }
        // 规则集合基于 ConcurrentHashMap，contains(null) 会抛 NPE；租户或用户为空时视为不在名单内。
        if (!rule.getTenants().isEmpty() && (tenantId == null || !rule.getTenants().contains(tenantId))) {
            return false;
        }
        if (!rule.getUsers().isEmpty() && (userId == null || !rule.getUsers().contains(userId))) {
            return false;
        }
        if (rule.getPercentage() >= 100) {
            return true;
        }
        String subject = isBlank(userId) ? tenantId : userId;
        // 没有用户也没有租户时无法稳定分桶，部分灰度下不开启。
        return !isBlank(subject) && bucket(feature, subject) < rule.getPercentage();
    }

    /**
     * 计算 0–99 的稳定分桶；功能名参与计算，同一用户在不同功能上的分桶互不相关。
     */
    static int bucket(String feature, String subject) {
        CRC32 crc = new CRC32();
        crc.update((feature + ":" + subject).getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % 100);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
