package com.chaos.core.text;

/**
 * 字符串取值的小工具。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class TextValues {

    private TextValues() {
    }

    /**
     * 返回第一个非空白的值，原样返回（不去除首尾空白）。
     *
     * @param values 候选值，允许包含 {@code null}
     * @return 第一个非空白值；全部为空时返回空串
     */
    public static String firstNonBlank(String... values) {
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }

    /**
     * 返回第一个非空白的值，并去除首尾空白。
     *
     * @param values 候选值，允许包含 {@code null}
     * @return 第一个非空白值（已去除首尾空白）；全部为空时返回空串
     */
    public static String firstNonBlankTrimmed(String... values) {
        return firstNonBlank(values).trim();
    }
}
