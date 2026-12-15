package com.chaos.examples.crm.api.dto;

import java.time.LocalDateTime;

/**
 * 客户档案跨服务传输对象（DTO）。
 *
 * <p>仅暴露基础类型字段，不泄漏 {@code crm-customer} 内部 MyBatis Entity 或数据库表结构。</p>
 *
 * @param id 客户主键
 * @param customerCode 客户编码
 * @param name 客户名称
 * @param level 客户等级（如 {@code STANDARD} / {@code VIP}）
 * @param status 客户状态（如 {@code ACTIVE} / {@code FROZEN}）
 * @param createdAt 创建时间
 * @author Michael
 * @since 1.0.0
 */
public record CustomerProfileDTO(
        Long id,
        String customerCode,
        String name,
        String level,
        String status,
        LocalDateTime createdAt
) {
}
