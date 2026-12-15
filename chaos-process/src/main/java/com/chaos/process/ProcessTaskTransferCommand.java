package com.chaos.process;

import com.chaos.core.annotation.Beta;

/**
 * 转办或委派命令。
 *
 * <ul>
 *     <li>转办：任务交给目标用户，由目标用户办理并推进流程，原办理人不再参与；</li>
 *     <li>委派：任务交给目标用户处理（如补充材料、给出意见），目标用户“办理”后任务回到原办理人，由原办理人继续办理。</li>
 * </ul>
 *
 * @param tenantId 租户
 * @param taskId 任务
 * @param operatorId 操作人，必须是任务当前办理人
 * @param targetUserId 目标用户
 * @param comment 说明
 * @param expectedVersion 期望的任务版本
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ProcessTaskTransferCommand(
        String tenantId,
        String taskId,
        String operatorId,
        String targetUserId,
        String comment,
        long expectedVersion) {
}
