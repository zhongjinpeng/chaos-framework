package com.chaos.codegen;

/**
 * 生成源码中不可信文本（DDL/JDBC 表注释、列注释、表名、作者署名）的上下文转义。
 *
 * <p>javac 在词法分析前就处理 Unicode 转义，注释里的“反斜杠 + u002a/”同样会闭合 Javadoc，
 * 因此 Javadoc 转义必须连同反斜杠一起处理，不能只替换 {@code *}{@code /}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class SourceText {

    private SourceText() {
    }

    /**
     * 转义写入 Javadoc 正文的文本：控制字符（含换行）替换为空格；{@code &}、{@code <}、{@code >}、{@code @}、
     * 反斜杠转为 HTML 实体；{@code *}{@code /} 改写为 {@code *&#47;}，首尾的 {@code /}、{@code *} 也转为实体，
     * 避免与相邻的固定文本拼出注释结束符。
     *
     * @param text 原始文本，可为 {@code null}
     * @return 可安全放入 Javadoc 的文本
     */
    static String escapeJavadoc(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '@' -> sb.append("&#64;");
                case '\\' -> sb.append("&#92;");
                case '/' -> sb.append(i == 0 || text.charAt(i - 1) == '*' ? "&#47;" : "/");
                case '*' -> sb.append(i == text.length() - 1 ? "&#42;" : "*");
                default -> sb.append(Character.isISOControl(ch) ? ' ' : ch);
            }
        }
        return sb.toString();
    }

    /**
     * 转义写入 Java 字符串字面量的文本：反斜杠与双引号转义，换行/回车/制表符写成转义序列，其余控制字符替换为空格。
     *
     * @param text 原始文本，可为 {@code null}
     * @return 可安全放入双引号字面量的文本
     */
    static String escapeJavaString(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(Character.isISOControl(ch) ? ' ' : ch);
            }
        }
        return sb.toString();
    }

    /**
     * 转义写入 SpEL 模板（{@code @OperationLog#description}）的字面文本：在 {@code #} 与左花括号之间插入空格，
     * 使其不再被 {@code TemplateParserContext} 识别为表达式起始符。结果仍需再经 {@link #escapeJavaString(String)}。
     *
     * @param text 原始文本，可为 {@code null}
     * @return 不含表达式起始符的文本
     */
    static String escapeSpelTemplateText(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String result = text;
        while (result.contains("#{")) {
            result = result.replace("#{", "# {");
        }
        return result;
    }

    /**
     * 转义写入 XML 属性值或文本节点的内容。
     *
     * @param text 原始文本，可为 {@code null}
     * @return XML 安全文本
     */
    static String escapeXml(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&apos;");
                default -> sb.append(Character.isISOControl(ch) ? ' ' : ch);
            }
        }
        return sb.toString();
    }
}
