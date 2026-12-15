package com.chaos.core.feature;

import com.chaos.core.annotation.Beta;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 功能开关规则。各条件同时满足才开启：总开关打开，且（未配置租户或租户在列表中），且（未配置用户或用户在列表中），
 * 且按用户（无用户时按租户）计算的稳定分桶落在灰度比例内。
 *
 * <p>普通 JavaBean，可直接绑定配置 {@code chaos.feature.flags.<功能名>.*}，同时保证动态刷新期间并发读取线程安全。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class FeatureRule {

    /**
     * 总开关；关闭时其余条件不再判断。
     */
    private volatile boolean enabled = false;

    /**
     * 只对这些租户开启；为空表示不按租户限制。
     */
    private volatile Set<String> tenants = ConcurrentHashMap.newKeySet();

    /**
     * 只对这些用户开启；为空表示不按用户限制。
     */
    private volatile Set<String> users = ConcurrentHashMap.newKeySet();

    /**
     * 灰度比例 0–100。同一用户（或租户）的分桶结果固定，比例调大时已开启的用户保持开启。
     */
    private volatile int percentage = 100;

    /**
     * 创建当前规则的独立线程安全副本。
     *
     * @param source 源规则
     * @return 规则副本
     */
    public static FeatureRule copyOf(FeatureRule source) {
        FeatureRule copy = new FeatureRule();
        if (source == null) {
            return copy;
        }
        copy.setEnabled(source.isEnabled());
        copy.setTenants(source.getTenants());
        copy.setUsers(source.getUsers());
        copy.setPercentage(source.getPercentage());
        return copy;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Set<String> getTenants() {
        return tenants;
    }

    public void setTenants(Set<String> tenants) {
        Set<String> next = ConcurrentHashMap.newKeySet();
        if (tenants != null) {
            next.addAll(tenants);
        }
        this.tenants = next;
    }

    public Set<String> getUsers() {
        return users;
    }

    public void setUsers(Set<String> users) {
        Set<String> next = ConcurrentHashMap.newKeySet();
        if (users != null) {
            next.addAll(users);
        }
        this.users = next;
    }

    public int getPercentage() {
        return percentage;
    }

    public void setPercentage(int percentage) {
        this.percentage = Math.max(0, Math.min(100, percentage));
    }
}
