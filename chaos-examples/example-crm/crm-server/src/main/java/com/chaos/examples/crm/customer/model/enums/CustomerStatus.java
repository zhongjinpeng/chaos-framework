package com.chaos.examples.crm.customer.model.enums;

import com.chaos.core.dict.DictEnum;

/**
 * 客户状态。登记为字典 {@value #DICT_TYPE}（{@code chaos.web.dict.enums}），响应中的 {@code status} 自动追加 {@code statusLabel}。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum CustomerStatus implements DictEnum {

    /**
     * 正常。
     */
    ACTIVE("ACTIVE", "正常"),

    /**
     * 已冻结：不能创建售后工单、不能发放积分。
     */
    FROZEN("FROZEN", "已冻结");

    /**
     * 字典类型。
     */
    public static final String DICT_TYPE = "crm_customer_status";

    private final String code;

    private final String label;

    CustomerStatus(String code, String label) {
        this.code = code;
        this.label = label;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String label() {
        return label;
    }
}
