package com.chaos.examples.crm.api.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 跨服务创建客户档案请求契约。
 *
 * @param customerCode 客户编码
 * @param name 客户名称
 * @param mobile 联系手机号
 * @param level 客户等级
 * @author Michael
 * @since 1.0.0
 */
public record CreateCustomerApiRequest(
        @NotBlank(message = "customerCode must not be blank")
        String customerCode,
        @NotBlank(message = "name must not be blank")
        String name,
        @NotBlank(message = "mobile must not be blank")
        @Pattern(regexp = "^1\\d{10}$", message = "mobile must be an 11-digit mainland mobile number")
        String mobile,
        String level
) {
}
