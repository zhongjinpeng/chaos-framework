package com.chaos.excel.internal.poi;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Excel 数字单元格只保留 15 位有效数字，超出的长整数与高精度小数必须按文本写入，否则末尾几位会被静默改掉。
 *
 * @author Michael
 * @since 4.4.0
 */
final class NumberPrecision {

    private static final int MAX_SIGNIFICANT_DIGITS = 15;

    private NumberPrecision() {
    }

    /**
     * 数字单元格无法精确保存该值时返回应写入的文本，否则返回 {@code null}。
     */
    static String textIfLossy(Number number) {
        if (number instanceof Long || number instanceof BigInteger) {
            // 整数多为 ID、单号，按总位数判断，避免同一列里末尾为 0 的值显示成科学计数法
            BigDecimal value = new BigDecimal(number.toString());
            return value.precision() > MAX_SIGNIFICANT_DIGITS ? number.toString() : null;
        }
        if (number instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros().precision() > MAX_SIGNIFICANT_DIGITS ? decimal.toPlainString() : null;
        }
        return null;
    }
}
