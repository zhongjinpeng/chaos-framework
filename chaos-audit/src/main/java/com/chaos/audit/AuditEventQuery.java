package com.chaos.audit;

import com.chaos.core.result.PageQuery;
import java.time.Instant;

/**
 * 审计事件查询条件。所有条件都可为空；租户为空表示不按租户过滤（只应在平台管理端使用）。
 *
 * @param tenantId 租户
 * @param principalId 主体（用户 ID）
 * @param actionPrefix 动作前缀，如 {@link AuditAction#AUTH_LOGIN_PREFIX} 查询登录日志，{@code operation.} 查询操作日志
 * @param outcome 结果
 * @param from 开始时间（含）
 * @param to 结束时间（不含）
 * @param page 分页
 * @author Michael
 * @since 1.0.0
 */
public record AuditEventQuery(
        String tenantId,
        String principalId,
        String actionPrefix,
        AuditOutcome outcome,
        Instant from,
        Instant to,
        PageQuery page) {

    /**
     * 默认分页。
     */
    public AuditEventQuery {
        page = page == null ? new PageQuery(1, 20) : page;
    }
}
