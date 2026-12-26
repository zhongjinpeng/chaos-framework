package com.chaos.ai.support;

/**
 * 每日 token 上限的来源。上限由管理员在页面上维护、各租户不同时，业务应用注册自己的实现；
 * 默认对全部租户使用 {@code chaos.ai.quota} 里的同一组上限。
 *
 * <p>每次调用模型都会读取，实现应使用本地缓存。抛出异常时按没有上限处理并记录告警。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface TokenQuotaLimits {

    /**
     * 租户当前的上限。
     *
     * @param tenantId 租户，没有租户上下文时为 {@code null}
     */
    Limits of(String tenantId);

    /**
     * 上限。
     *
     * @param tenantDailyTokens 整个租户每天的 token 上限，{@code null} 表示不限
     * @param userDailyTokens   租户内每个用户每天的 token 上限，{@code null} 表示不限
     */
    record Limits(Long tenantDailyTokens, Long userDailyTokens) {

        /** 不限。 */
        public static final Limits NONE = new Limits(null, null);

        public Limits {
            if (tenantDailyTokens != null && tenantDailyTokens <= 0) {
                throw new IllegalArgumentException("tenantDailyTokens must be positive");
            }
            if (userDailyTokens != null && userDailyTokens <= 0) {
                throw new IllegalArgumentException("userDailyTokens must be positive");
            }
        }
    }
}
