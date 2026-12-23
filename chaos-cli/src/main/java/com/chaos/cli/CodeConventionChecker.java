package com.chaos.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按《业务项目开发规范》检查单个 Java 源文件中可以机械判断的规则，供 {@code chaos doctor} 调用。
 *
 * <p>覆盖的规则：</p>
 * <ul>
 *     <li>第 5.2 节：禁止路径传参（{@code @PathVariable}、映射路径中的 {@code {...}} 占位符）；</li>
 *     <li>第 5.3 节：只允许 {@code GET} 与 {@code POST}；</li>
 *     <li>第 5.4 节：{@code GET} 请求的 {@code @RequestParam} 不超过 3 个；</li>
 *     <li>第 16.1 节：Mapper 接口上不写注解 SQL；</li>
 *     <li>第 16.1 节：不使用 {@code JdbcTemplate} 等 Spring JDBC 类型，标注 {@code @SuppressWarnings("chaos-jdbc")} 的类除外；</li>
 *     <li>第 16.2 节：Java 代码中不向 {@code last/apply/inSql} 等方法传入 SQL 字符串。</li>
 * </ul>
 *
 * <p>检查前先去掉注释，避免注释中的示例代码被误报。变量命名与魔法值无法可靠地机械判断，由代码评审保证。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class CodeConventionChecker {

    /**
     * {@code GET} 请求允许的最大查询参数个数。
     */
    static final int MAX_GET_PARAMETERS = 3;

    private static final Pattern MAPPING_WITH_PATH = Pattern.compile(
            "@(GetMapping|PostMapping|RequestMapping|PutMapping|DeleteMapping|PatchMapping"
                    + "|HttpExchange|GetExchange|PostExchange|PutExchange|DeleteExchange|PatchExchange)\\s*\\(([^)]*)\\)");

    private static final Pattern PATH_PLACEHOLDER = Pattern.compile("\"[^\"]*\\{[^}\"]*}[^\"]*\"");

    private static final Pattern FORBIDDEN_METHOD = Pattern.compile(
            "@(PutMapping|DeleteMapping|PatchMapping|PutExchange|DeleteExchange|PatchExchange)\\b"
                    + "|RequestMethod\\.(PUT|DELETE|PATCH)\\b");

    private static final Pattern GET_MAPPING = Pattern.compile("@(GetMapping|GetExchange)\\b");

    private static final Pattern ANNOTATION_SQL = Pattern.compile(
            "@(Select|Insert|Update|Delete)(Provider)?\\s*\\(");

    private static final Pattern JDBC_ACCESS = Pattern.compile("\\borg\\.springframework\\.jdbc\\.(?:core|object)\\.");

    private static final Pattern JDBC_EXEMPTION = Pattern.compile(
            "@SuppressWarnings\\s*\\([^)]*\"chaos-jdbc\"[^)]*\\)");

    private static final Pattern SQL_FRAGMENT = Pattern.compile(
            "\\.(last|apply|inSql|notInSql|exists|notExists)\\s*\\(\\s*\"");

    private CodeConventionChecker() {
    }

    /**
     * 检查一个 Java 源文件。
     *
     * @param displayPath 问题描述中显示的文件路径
     * @param source 源码文本
     * @return 违反规范的问题列表，格式为 {@code 文件:行号 说明}；无问题时为空
     */
    public static List<String> check(String displayPath, String source) {
        String code = stripComments(source);
        List<String> issues = new ArrayList<>();
        if (code.contains("@PathVariable")) {
            issues.add(at(displayPath, code, code.indexOf("@PathVariable"),
                    "禁止路径传参：不使用 @PathVariable，参数放在查询参数或请求体（开发规范 5.2）"));
        }
        Matcher mapping = MAPPING_WITH_PATH.matcher(code);
        while (mapping.find()) {
            if (PATH_PLACEHOLDER.matcher(mapping.group(2)).find()) {
                issues.add(at(displayPath, code, mapping.start(),
                        "禁止路径传参：映射路径中不出现 {...} 占位符（开发规范 5.2）"));
            }
        }
        Matcher forbidden = FORBIDDEN_METHOD.matcher(code);
        while (forbidden.find()) {
            issues.add(at(displayPath, code, forbidden.start(),
                    "只允许 GET 与 POST，写操作使用 POST（开发规范 5.3）"));
        }
        Matcher get = GET_MAPPING.matcher(code);
        while (get.find()) {
            String signature = signatureAfter(code, get.end());
            int parameters = count(signature, "@RequestParam");
            if (parameters > MAX_GET_PARAMETERS) {
                issues.add(at(displayPath, code, get.start(), "GET 请求有 " + parameters
                        + " 个查询参数，超过 " + MAX_GET_PARAMETERS + " 个时改用 POST 与请求对象（开发规范 5.4）"));
            }
        }
        if (code.contains("org.apache.ibatis.annotations")) {
            Matcher sql = ANNOTATION_SQL.matcher(code);
            while (sql.find()) {
                issues.add(at(displayPath, code, sql.start(),
                        "SQL 只写在 Mapper XML 中，Mapper 接口上不使用 @" + sql.group(1)
                                + (sql.group(2) == null ? "" : sql.group(2)) + "（开发规范 16.1）"));
            }
        }
        Matcher jdbc = JDBC_ACCESS.matcher(code);
        if (jdbc.find() && !JDBC_EXEMPTION.matcher(code).find()) {
            issues.add(at(displayPath, code, jdbc.start(),
                    "业务代码不使用 JdbcTemplate / JdbcClient，请改用 MyBatis Mapper；确需使用时标注 "
                            + "@SuppressWarnings(\"chaos-jdbc\") 并写明原因（开发规范 16.1）"));
        }
        Matcher fragment = SQL_FRAGMENT.matcher(code);
        while (fragment.find()) {
            issues.add(at(displayPath, code, fragment.start(),
                    "Java 代码中不拼接 SQL 片段：" + fragment.group(1) + "(\"...\")（开发规范 16.2）"));
        }
        return issues;
    }

    /**
     * 截取注解之后、方法体或分号之前的方法签名，跳过括号内的内容，避免注解参数中的花括号提前截断。
     */
    private static String signatureAfter(String code, int from) {
        int depth = 0;
        for (int i = from; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && (c == '{' || c == ';')) {
                return code.substring(from, i);
            }
        }
        return code.substring(from);
    }

    private static int count(String text, String token) {
        int count = 0;
        for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + token.length())) {
            count++;
        }
        return count;
    }

    private static String at(String displayPath, String code, int offset, String message) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return displayPath + ":" + line + " " + message;
    }

    /**
     * 去掉块注释与行注释，保留换行以维持行号；字符串中的 {@code //}（如 URL）不受影响。
     */
    static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        boolean inString = false;
        boolean inChar = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : '\0';
            if (!inString && !inChar && c == '/' && next == '*') {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? source.length() : end + 2;
                for (int j = i; j < end; j++) {
                    if (source.charAt(j) == '\n') {
                        out.append('\n');
                    }
                }
                i = end - 1;
                continue;
            }
            if (!inString && !inChar && c == '/' && next == '/') {
                int end = source.indexOf('\n', i);
                i = (end < 0 ? source.length() : end) - 1;
                continue;
            }
            if (c == '"' && !inChar && (i == 0 || source.charAt(i - 1) != '\\')) {
                inString = !inString;
            } else if (c == '\'' && !inString && (i == 0 || source.charAt(i - 1) != '\\')) {
                inChar = !inChar;
            }
            out.append(c);
        }
        return out.toString();
    }
}
