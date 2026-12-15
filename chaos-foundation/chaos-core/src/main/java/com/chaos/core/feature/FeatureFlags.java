package com.chaos.core.feature;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContext;

/**
 * 功能开关查询。未配置的功能视为关闭。
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface FeatureFlags {

    /**
     * 按当前请求的租户与用户判断功能是否开启。
     *
     * @param feature 功能名
     * @return 开启时返回 {@code true}
     */
    default boolean enabled(String feature) {
        return enabled(feature, RequestContext.tenantId(), RequestContext.userId());
    }

    /**
     * 按指定租户与用户判断功能是否开启，用于没有请求上下文的场景（定时任务、MQ 消费）。
     *
     * @param feature 功能名
     * @param tenantId 租户 ID，可为空
     * @param userId 用户 ID，可为空
     * @return 开启时返回 {@code true}
     */
    boolean enabled(String feature, String tenantId, String userId);
}
