package com.chaos.core.sensitive;

import java.util.regex.Pattern;

/**
 * 统一敏感字段与结构化日志文本脱敏工具。
 *
 * <p>同时服务于两类场景：</p>
 * <ul>
 *     <li>字段级精确脱敏：配合 {@link Sensitive} 与 {@link SensitiveStrategy} 对手机号、身份证号、银行卡、邮箱、姓名进行掩码；</li>
 *     <li>非结构化日志兜底脱敏：{@link #maskLogText(String)} 自动识别日志文本中的 {@code password/secret/token/authorization}
 *     键值对及常见手机号/身份证号，防止业务误打印敏感明文。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SensitiveMasker {

    private static final Pattern SECRET_KV_PATTERN = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|access[_-]?token|refresh[_-]?token|client[_-]?secret|authorization|api[_-]?key)"
                    + "(\\s*[:=]\\s*\"?)([^\"\\s,;\\]}]+)");

    private static final Pattern CN_MOBILE_PATTERN = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    private static final Pattern CN_ID_CARD_PATTERN = Pattern.compile(
            "(?<![0-9A-Za-z])([1-9]\\d{2})(\\d{11})([0-9Xx]{4})(?![0-9A-Za-z])");

    private SensitiveMasker() {
    }

    /**
     * 按保留前后缀码点数对字符串中间部分进行掩码。
     *
     * @param value 原始字符串
     * @param prefixKeep 保留前缀码点数
     * @param suffixKeep 保留后缀码点数
     * @param maskChar 掩码字符
     * @return 脱敏结果；{@code null} 或空串原样返回
     */
    public static String maskMiddle(String value, int prefixKeep, int suffixKeep, char maskChar) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        int[] codePoints = value.codePoints().toArray();
        int length = codePoints.length;
        int prefix = Math.max(0, prefixKeep);
        int suffix = Math.max(0, suffixKeep);
        if (prefix == 0 && suffix == 0) {
            return String.valueOf(maskChar).repeat(Math.min(length, 6));
        }
        if (length <= prefix + suffix) {
            if (length == 1) {
                return String.valueOf(maskChar);
            }
            return new String(codePoints, 0, 1) + String.valueOf(maskChar).repeat(length - 1);
        }
        int maskedCount = Math.min(length - prefix - suffix, 12);
        StringBuilder sb = new StringBuilder(length);
        if (prefix > 0) {
            sb.append(new String(codePoints, 0, prefix));
        }
        sb.append(String.valueOf(maskChar).repeat(maskedCount));
        if (suffix > 0) {
            sb.append(new String(codePoints, length - suffix, suffix));
        }
        return sb.toString();
    }

    /**
     * 对电子邮箱地址进行掩码。
     *
     * @param email 原始邮箱
     * @param maskChar 掩码字符
     * @return 脱敏后的邮箱
     */
    public static String maskEmail(String email, char maskChar) {
        if (email == null || email.isEmpty()) {
            return email;
        }
        int atIndex = email.indexOf('@');
        if (atIndex <= 0) {
            return maskMiddle(email, 1, 0, maskChar);
        }
        String local = email.substring(0, atIndex);
        String domain = email.substring(atIndex);
        int[] localPoints = local.codePoints().toArray();
        String first = new String(localPoints, 0, 1);
        return first + String.valueOf(maskChar).repeat(3) + domain;
    }

    /**
     * 对中英文姓名进行掩码。
     *
     * @param name 原始姓名
     * @param maskChar 掩码字符
     * @return 脱敏后的姓名
     */
    public static String maskName(String name, char maskChar) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        int[] codePoints = name.codePoints().toArray();
        if (codePoints.length == 1) {
            return String.valueOf(maskChar);
        }
        if (codePoints.length == 2) {
            return new String(codePoints, 0, 1) + maskChar;
        }
        return maskMiddle(name, 1, 1, maskChar);
    }

    /**
     * 对非结构化日志消息中的口令、令牌、手机号与身份证号执行兜底脱敏。
     *
     * @param message 原始日志文本
     * @return 脱敏后的安全日志文本
     */
    public static String maskLogText(String message) {
        if (message == null || message.isEmpty()) {
            return message;
        }
        String masked = SECRET_KV_PATTERN.matcher(message).replaceAll("$1$2******");
        masked = CN_ID_CARD_PATTERN.matcher(masked).replaceAll("$1***********$3");
        masked = CN_MOBILE_PATTERN.matcher(masked).replaceAll("$1****$3");
        return masked;
    }
}
