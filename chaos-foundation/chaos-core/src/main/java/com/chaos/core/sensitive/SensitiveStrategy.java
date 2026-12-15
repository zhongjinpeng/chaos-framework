package com.chaos.core.sensitive;

/**
 * 内置敏感数据脱敏策略。
 *
 * <p>按 Unicode 码点安全切分，不会截断代理对字符；长度不足以同时保留前后缀时退化为安全掩码，防止短值泄露明文。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public enum SensitiveStrategy {

    /**
     * 中国大陆及国际手机号：保留前 3 位与后 4 位（如 {@code 138****5678}）。
     */
    MOBILE {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            return SensitiveMasker.maskMiddle(value, 3, 4, maskChar);
        }
    },

    /**
     * 身份证件号：保留前 3 位与后 4 位（如 {@code 110***********1234}）。
     */
    ID_CARD {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            return SensitiveMasker.maskMiddle(value, 3, 4, maskChar);
        }
    },

    /**
     * 电子邮箱：{@code @} 前用户名仅保留首字符，域名原样保留（如 {@code m***@example.com}）。
     */
    EMAIL {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            return SensitiveMasker.maskEmail(value, maskChar);
        }
    },

    /**
     * 银行卡号：保留前 4 位与后 4 位（如 {@code 6222********8888}）。
     */
    BANK_CARD {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            return SensitiveMasker.maskMiddle(value, 4, 4, maskChar);
        }
    },

    /**
     * 姓名：2 字姓名保留首字（如 {@code 张*}），3 字及以上保留首尾字（如 {@code 欧**阳}）。
     */
    NAME {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            return SensitiveMasker.maskName(value, maskChar);
        }
    },

    /**
     * 详细地址：仅保留前 6 个字符（省市区级别），后续门牌号统一掩码。
     */
    ADDRESS {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            return SensitiveMasker.maskMiddle(value, 6, 0, maskChar);
        }
    },

    /**
     * 密钥、口令、Token：固定输出 6 位掩码字符，不暴露真实长度。
     */
    SECRET {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            if (value == null || value.isEmpty()) {
                return value;
            }
            return String.valueOf(maskChar).repeat(6);
        }
    },

    /**
     * 自定义前后缀保留位数。
     */
    CUSTOM {
        @Override
        public String mask(String value, int prefixKeep, int suffixKeep, char maskChar) {
            return SensitiveMasker.maskMiddle(value, Math.max(0, prefixKeep), Math.max(0, suffixKeep), maskChar);
        }
    };

    /**
     * 使用默认参数脱敏字符串。
     *
     * @param value 原始敏感字符串
     * @return 脱敏后的字符串
     */
    public String mask(String value) {
        return mask(value, 2, 2, '*');
    }

    /**
     * 按指定参数脱敏字符串。
     *
     * @param value 原始敏感字符串
     * @param prefixKeep 保留前缀长度（仅 {@link #CUSTOM} 使用）
     * @param suffixKeep 保留后缀长度（仅 {@link #CUSTOM} 使用）
     * @param maskChar 掩码字符
     * @return 脱敏后的字符串
     */
    public abstract String mask(String value, int prefixKeep, int suffixKeep, char maskChar);
}
