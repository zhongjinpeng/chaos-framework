package com.chaos.tenant;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * 租户套餐信息。
 *
 * @param code 套餐编码
 * @param name 套餐名称
 * @param expiresAt 套餐到期时间
 * @param quotas 套餐配额，key 为配额编码，value 为配额值
 * @author Michael
 * @since 1.0.0
 */
public record TenantPlan(
        String code,
        String name,
        Instant expiresAt,
        Map<String, Long> quotas
) {

    /**
     * 规范化套餐字段，避免下游治理逻辑处理空指针。
     */
    public TenantPlan {
        code = Objects.requireNonNullElse(code, "").trim();
        name = Objects.requireNonNullElse(name, "").trim();
        quotas = quotas == null ? Map.of() : Map.copyOf(quotas);
    }

    /**
     * 返回空套餐。
     */
    public static TenantPlan empty() {
        return new TenantPlan("", "", null, Map.of());
    }

    /**
     * 判断当前套餐在给定时间点是否已过期。
     *
     * @param now 当前参考时间，不能为空
     * @return 已配置到期时间且不晚于 {@code now} 时返回 {@code true}
     */
    public boolean isExpired(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        return expiresAt != null && !expiresAt.isAfter(now);
    }
}
