package com.chaos.ai.support;

import java.time.Instant;
import java.util.Objects;

/**
 * 等待用户确认的工具调用。
 *
 * @param id            确认编号
 * @param tool          工具名称
 * @param argumentsJson 参数，确认界面应完整展示给用户
 * @param tenantId      发起租户，没有时为空串
 * @param userId        发起用户，只有本人可以确认
 * @param expiresAt     过期时间
 * @author Michael
 * @since 4.4.0
 */
public record ToolConfirmation(String id, String tool, String argumentsJson, String tenantId, String userId,
                               Instant expiresAt) {

    public ToolConfirmation {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(argumentsJson, "argumentsJson");
        tenantId = tenantId == null ? "" : tenantId;
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }
}
