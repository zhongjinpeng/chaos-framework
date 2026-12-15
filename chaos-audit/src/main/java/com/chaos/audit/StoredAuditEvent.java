package com.chaos.audit;

/**
 * 已持久化的审计事件。
 *
 * @param id 记录主键
 * @param event 事件
 * @author Michael
 * @since 1.0.0
 */
public record StoredAuditEvent(String id, AuditEvent event) {
}
