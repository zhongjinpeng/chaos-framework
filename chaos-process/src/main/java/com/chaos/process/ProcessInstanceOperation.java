package com.chaos.process;

import com.chaos.core.annotation.Beta;

/**
 * 实例级操作：撤回、取消、挂起、恢复。
 *
 * <p>撤回只允许发起人操作；取消、挂起、恢复由调用方先校验权限（如 {@code @RequireAccess} 管理员动作），引擎不做权限判断。</p>
 *
 * @param tenantId 租户
 * @param instanceId 实例
 * @param operatorId 操作人
 * @param reason 原因
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ProcessInstanceOperation(String tenantId, String instanceId, String operatorId, String reason) {
}
