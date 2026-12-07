package com.chaos.examples.crm.customer.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 创建客户档案入参 DTO。
 *
 * @param customerCode 客户编码
 * @param name 客户名称
 * @param mobile 联系手机号
 * @param level 客户等级（默认 {@code STANDARD}）
 * @author Michael
 * @since 1.0.0
 */
public record CreateCustomerDTO(
        @NotBlank(message = "客户编码不能为空")
        String customerCode,
        @NotBlank(message = "客户名称不能为空")
        String name,
        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1\\d{10}$", message = "手机号格式不合法")
        String mobile,
        String level
) {
}
