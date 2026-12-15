package com.chaos.codegen.naming;

import java.util.List;
import java.util.Locale;

/**
 * 默认下划线转驼峰与表前缀剥离命名策略。
 *
 * @author Michael
 * @since 1.0.0
 */
public class DefaultNamingStrategy implements NamingStrategy {

    private final List<String> stripTablePrefixes;

    /**
     * 使用常见企业级表前缀（{@code t_}, {@code biz_}, {@code sys_}）创建默认命名策略。
     */
    public DefaultNamingStrategy() {
        this(List.of("t_", "biz_", "sys_"));
    }

    /**
     * 使用自定义表前缀列表创建命名策略。
     *
     * @param stripTablePrefixes 需要剥离的表名前缀列表
     */
    public DefaultNamingStrategy(List<String> stripTablePrefixes) {
        this.stripTablePrefixes = stripTablePrefixes == null ? List.of() : List.copyOf(stripTablePrefixes);
    }

    @Override
    public String tableToEntityName(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("tableName must not be blank");
        }
        String raw = unquote(tableName.strip());
        String lower = raw.toLowerCase(Locale.ROOT);
        for (String prefix : stripTablePrefixes) {
            if (prefix != null && !prefix.isEmpty()
                    && lower.startsWith(prefix.toLowerCase(Locale.ROOT))
                    && raw.length() > prefix.length()) {
                raw = raw.substring(prefix.length());
                break;
            }
        }
        String pascal = toPascalCase(raw);
        if (pascal.isEmpty()) {
            throw new IllegalArgumentException("Table name '" + tableName + "' does not contain any letter or digit");
        }
        // 类名会作为文件名使用，数字开头时补前缀以保证是合法 Java 标识符
        return Character.isDigit(pascal.charAt(0)) ? "Table" + pascal : pascal;
    }

    @Override
    public String columnToFieldName(String columnName) {
        if (columnName == null || columnName.isBlank()) {
            throw new IllegalArgumentException("columnName must not be blank");
        }
        String pascal = toPascalCase(unquote(columnName.strip()));
        if (pascal.isEmpty()) {
            throw new IllegalArgumentException("Column name '" + columnName + "' does not contain any letter or digit");
        }
        if (Character.isDigit(pascal.charAt(0))) {
            return "column" + pascal;
        }
        String field = Character.toLowerCase(pascal.charAt(0)) + pascal.substring(1);
        return JavaNames.isReserved(field) ? field + "Value" : field;
    }

    @Override
    public String entityToRestPath(String entityName) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < entityName.length(); i++) {
            char ch = entityName.charAt(i);
            if (Character.isUpperCase(ch)) {
                if (i > 0) {
                    sb.append('-');
                }
                sb.append(Character.toLowerCase(ch));
            } else {
                sb.append(ch);
            }
        }
        String base = sb.toString();
        if (base.endsWith("y") && base.length() > 1 && !"aeiou".contains(String.valueOf(base.charAt(base.length() - 2)))) {
            return base.substring(0, base.length() - 1) + "ies";
        }
        return base.endsWith("s") ? base : base + "s";
    }

    /**
     * 把名称按非字母数字字符切分后转换为 PascalCase，例如 {@code order_item} 转为 {@code OrderItem}。
     *
     * <p>每个片段先整体转小写再首字母大写，因此 {@code ORDER_ITEM} 同样得到 {@code OrderItem}。
     * 下划线、中划线、空白以及 {@code /}、{@code .}、{@code $} 等所有非字母数字字符都视为分隔符并被丢弃，
     * 结果只含字母与数字，不会影响生成文件路径。</p>
     *
     * @param input 原始名称，不能为 {@code null}
     * @return PascalCase 名称；输入不含任何字母数字时返回空字符串
     */
    public static String toPascalCase(String input) {
        String[] parts = input.split("[^\\p{L}\\p{Nd}]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty()) {
                String lower = part.toLowerCase(Locale.ROOT);
                sb.append(Character.toUpperCase(lower.charAt(0))).append(lower.substring(1));
            }
        }
        return sb.toString();
    }

    private static String unquote(String identifier) {
        if (identifier.length() >= 2
                && ((identifier.startsWith("`") && identifier.endsWith("`"))
                || (identifier.startsWith("\"") && identifier.endsWith("\"")))) {
            return identifier.substring(1, identifier.length() - 1);
        }
        return identifier;
    }
}
