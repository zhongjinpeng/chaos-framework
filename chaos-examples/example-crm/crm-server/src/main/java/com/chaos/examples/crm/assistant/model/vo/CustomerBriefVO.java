package com.chaos.examples.crm.assistant.model.vo;

import com.chaos.examples.crm.customer.model.vo.CustomerVO;

/**
 * 交给模型的客户概要。工具结果会发送给模型厂商，只放回答问题需要的字段：不含手机号等个人信息
 * （{@code CustomerVO} 上的 {@code @Sensitive} 只对 HTTP 与日志生效，工具序列化不经过它）。
 *
 * @param id 客户主键
 * @param customerCode 客户编码
 * @param name 客户名称
 * @param level 客户等级
 * @param status 客户状态
 * @author Michael
 * @since 4.1.0
 */
public record CustomerBriefVO(Long id, String customerCode, String name, String level, String status) {

    public static CustomerBriefVO from(CustomerVO customer) {
        return new CustomerBriefVO(customer.id(), customer.customerCode(), customer.name(), customer.level(),
                customer.status());
    }
}
