package com.chaos.codegen.naming;

import java.util.Set;

/**
 * Java 标识符与包名合法性校验。
 *
 * <p>生成器把类名、字段名与包名直接拼进源码和文件路径，来自 DDL/JDBC 或命令行的名称必须先经此校验，
 * 防止 {@code /}、{@code .}、换行等字符影响输出路径或注入源码。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class JavaNames {

    private static final Set<String> RESERVED = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
            "volatile", "while", "true", "false", "null", "_");

    private JavaNames() {
    }

    /**
     * 判断名称是否为合法 Java 标识符（非关键字/字面量，不含可忽略控制字符与 {@code $}）。
     *
     * @param name 待校验名称
     * @return 合法时返回 {@code true}
     */
    public static boolean isIdentifier(String name) {
        if (name == null || name.isEmpty() || RESERVED.contains(name)) {
            return false;
        }
        int first = name.codePointAt(0);
        if (!Character.isJavaIdentifierStart(first) || first == '$') {
            return false;
        }
        return name.codePoints().allMatch(cp -> Character.isJavaIdentifierPart(cp)
                && !Character.isIdentifierIgnorable(cp)
                && cp != '$');
    }

    /**
     * 判断名称是否为合法 Java 包名（以 {@code .} 分隔的若干合法标识符）。
     *
     * @param packageName 待校验包名
     * @return 合法时返回 {@code true}
     */
    public static boolean isPackageName(String packageName) {
        if (packageName == null || packageName.isEmpty()
                || packageName.startsWith(".") || packageName.endsWith(".")) {
            return false;
        }
        for (String segment : packageName.split("\\.", -1)) {
            if (!isIdentifier(segment)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断名称是否为 Java 关键字或保留字面量。
     *
     * @param name 待判断名称
     * @return 是关键字或字面量时返回 {@code true}
     */
    public static boolean isReserved(String name) {
        return RESERVED.contains(name);
    }
}
