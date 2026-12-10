package com.chaos.ai.support;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 基于正则的脱敏，内置中国大陆手机号、身份证号、银行卡号与邮箱规则，保留首尾便于模型理解上下文。
 *
 * <p>正则脱敏只能覆盖格式固定的数据，姓名、地址等自由文本识别不了；数据不能出域的场景应使用私有化部署的模型。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class RegexTextMasker implements TextMasker {

    /** 身份证号：18 位，保留前 6 位与后 4 位。需排在银行卡规则之前。 */
    public static final Rule ID_CARD = new Rule("id-card",
            Pattern.compile("(?<![0-9A-Za-z])(\\d{6})\\d{8}(\\d{3}[0-9Xx])(?![0-9A-Za-z])"), "$1********$2");
    /** 手机号：11 位，保留前 3 位与后 4 位。 */
    public static final Rule MOBILE = new Rule("mobile",
            Pattern.compile("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)"), "$1****$2");
    /** 银行卡号：16 到 19 位，保留前 4 位与后 4 位。 */
    public static final Rule BANK_CARD = new Rule("bank-card",
            Pattern.compile("(?<!\\d)(\\d{4})\\d{8,11}(\\d{4})(?!\\d)"), "$1********$2");
    /** 邮箱：保留首字符与域名。 */
    public static final Rule EMAIL = new Rule("email",
            Pattern.compile("([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*(@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})"), "$1***$2");

    /** 内置规则，按应用顺序排列。 */
    public static final List<Rule> BUILT_IN = List.of(ID_CARD, MOBILE, BANK_CARD, EMAIL);

    private final List<Rule> rules;

    public RegexTextMasker(Collection<Rule> rules) {
        this.rules = List.copyOf(rules);
    }

    /**
     * 内置规则加自定义规则。
     */
    public static RegexTextMasker withBuiltIns(Collection<Rule> extraRules) {
        List<Rule> all = new ArrayList<>(BUILT_IN);
        all.addAll(extraRules);
        return new RegexTextMasker(all);
    }

    public List<Rule> rules() {
        return rules;
    }

    @Override
    public String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        for (Rule rule : rules) {
            result = rule.pattern().matcher(result).replaceAll(rule.replacement());
        }
        return result;
    }

    /**
     * 一条脱敏规则。
     *
     * @param name        名称，用于配置与日志
     * @param pattern     匹配的正则
     * @param replacement 替换内容，可引用分组（{@code $1}）
     */
    public record Rule(String name, Pattern pattern, String replacement) {

        public Rule {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(pattern, "pattern");
            Objects.requireNonNull(replacement, "replacement");
        }

        /**
         * 由正则字符串创建。
         */
        public static Rule of(String name, String regex, String replacement) {
            return new Rule(name, Pattern.compile(regex), replacement);
        }
    }
}
