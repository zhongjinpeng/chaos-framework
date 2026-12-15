package com.chaos.core.dict;

import java.util.Objects;

/**
 * 字典项。
 *
 * @param code 编码，存库与接口传输使用
 * @param label 展示文案
 * @param sort 排序号，越小越靠前
 * @author Michael
 * @since 1.0.0
 */
public record DictItem(String code, String label, int sort) {

    /**
     * 校验必填字段。
     */
    public DictItem {
        Objects.requireNonNull(code, "code must not be null");
        Objects.requireNonNull(label, "label must not be null");
    }
}
