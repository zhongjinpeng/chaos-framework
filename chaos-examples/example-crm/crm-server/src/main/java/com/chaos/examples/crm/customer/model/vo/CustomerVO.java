package com.chaos.examples.crm.customer.model.vo;

import com.chaos.core.dict.Dict;
import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import com.chaos.examples.crm.customer.entity.CustomerEntity;
import com.chaos.examples.crm.customer.model.enums.CustomerStatus;
import java.time.LocalDateTime;

/**
 * 客户档案视图对象（VO）。
 *
 * <p>手机号标注 {@link Sensitive}（{@link SensitiveStrategy#MOBILE}），在 HTTP JSON 序列化与日志输出时自动掩码。</p>
 *
 * @param id 客户主键
 * @param customerCode 客户编码
 * @param name 客户名称
 * @param mobile 联系手机号（自动脱敏）
 * @param level 客户等级
 * @param status 客户状态（响应中追加 {@code statusLabel}）
 * @param createdAt 创建时间
 * @author Michael
 * @since 1.0.0
 */
public record CustomerVO(
        Long id,
        String customerCode,
        String name,
        @Sensitive(SensitiveStrategy.MOBILE)
        String mobile,
        String level,
        @Dict(CustomerStatus.DICT_TYPE)
        String status,
        LocalDateTime createdAt
) {

    /**
     * 由持久化实体转换为对外视图对象。
     *
     * @param entity 客户持久化实体
     * @return 客户视图对象
     */
    public static CustomerVO fromEntity(CustomerEntity entity) {
        return new CustomerVO(
                entity.getId(),
                entity.getCustomerCode(),
                entity.getName(),
                entity.getMobile(),
                entity.getLevel(),
                entity.getStatus(),
                entity.getCreatedAt());
    }
}
