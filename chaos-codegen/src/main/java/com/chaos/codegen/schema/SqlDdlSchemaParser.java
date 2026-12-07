package com.chaos.codegen.schema;

import com.chaos.codegen.naming.DefaultNamingStrategy;
import com.chaos.codegen.naming.NamingStrategy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 零数据库依赖的离线 SQL DDL（{@code CREATE TABLE}）解析器。
 *
 * <p>使开发者在无运行态数据库连接的场景下（例如 CI 流水线或本地架构设计阶段），
 * 直接传入 {@code schema.sql} 即可批量解析多张表的字段、主键、长度约束与列注释。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SqlDdlSchemaParser {

    private static final Pattern CREATE_TABLE_HEADER = Pattern.compile(
            "(?is)\\bcreate\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?([`\"\\w.]+)\\s*\\(");

    private static final Pattern COMMENT_EXTRACT = Pattern.compile("(?i)comment\\s*=?\\s*'([^']*)'");

    private static final Pattern VARCHAR_LEN = Pattern.compile("(?i)(?:var)?char\\s*\\(\\s*(\\d+)\\s*\\)");

    private static final Pattern TABLE_PK_CONSTRAINT = Pattern.compile(
            "(?i)primary\\s+key\\s*\\(([^)]+)\\)");

    private final NamingStrategy namingStrategy;

    public SqlDdlSchemaParser() {
        this(new DefaultNamingStrategy());
    }

    public SqlDdlSchemaParser(NamingStrategy namingStrategy) {
        this.namingStrategy = Objects.requireNonNull(namingStrategy, "namingStrategy must not be null");
    }

    /**
     * 解析包含一条或多条 {@code CREATE TABLE} 语句的 SQL 文本。
     *
     * @param sqlText SQL DDL 脚本内容
     * @return 解析出的表结构列表
     */
    public List<TableModel> parse(String sqlText) {
        if (sqlText == null || sqlText.isBlank()) {
            return List.of();
        }
        String cleaned = sqlText.replaceAll("(?m)^\\s*--.*$", "");
        List<TableModel> tables = new ArrayList<>();
        Matcher matcher = CREATE_TABLE_HEADER.matcher(cleaned);
        int searchFrom = 0;
        while (matcher.find(searchFrom)) {
            String rawTable = stripQualifierAndQuotes(matcher.group(1));
            int bodyStart = matcher.end();
            int bodyEnd = findMatchingCloseParen(cleaned, bodyStart);
            if (bodyEnd < 0) {
                break;
            }
            String body = cleaned.substring(bodyStart, bodyEnd);
            int semicolonIdx = findUnquotedSemicolon(cleaned, bodyEnd + 1);
            int nextStart = semicolonIdx >= 0 ? semicolonIdx + 1 : cleaned.length();
            String tail = cleaned.substring(bodyEnd + 1, semicolonIdx >= 0 ? semicolonIdx : cleaned.length());
            String tableComment = extractComment(tail);
            List<ColumnModel> columns = parseColumns(body);
            if (!columns.isEmpty()) {
                tables.add(new TableModel(
                        rawTable,
                        namingStrategy.tableToEntityName(rawTable),
                        tableComment.isEmpty() ? rawTable : tableComment,
                        columns));
            }
            searchFrom = nextStart;
        }
        return List.copyOf(tables);
    }

    private static int findMatchingCloseParen(String text, int afterOpenParen) {
        int depth = 1;
        boolean inSingleQuote = false;
        for (int i = afterOpenParen; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && (i == 0 || text.charAt(i - 1) != '\\')) {
                inSingleQuote = !inSingleQuote;
            } else if (!inSingleQuote) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private static int findUnquotedSemicolon(String text, int start) {
        boolean inSingleQuote = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && (i == 0 || text.charAt(i - 1) != '\\')) {
                inSingleQuote = !inSingleQuote;
            } else if (!inSingleQuote && c == ';') {
                return i;
            }
        }
        return -1;
    }

    private List<ColumnModel> parseColumns(String body) {
        List<String> items = splitTopLevelComma(body);
        Set<String> pkCols = new LinkedHashSet<>();
        for (String item : items) {
            Matcher pkMatcher = TABLE_PK_CONSTRAINT.matcher(item);
            if (pkMatcher.find() && item.trim().toLowerCase(Locale.ROOT).matches("^(constraint\\s+\\S+\\s+)?primary\\s+key.*")) {
                for (String part : pkMatcher.group(1).split(",")) {
                    pkCols.add(stripQualifierAndQuotes(part).toLowerCase(Locale.ROOT));
                }
            }
        }
        List<ColumnModel> result = new ArrayList<>();
        for (String rawLine : items) {
            String line = rawLine.trim();
            if (line.isEmpty() || isTableConstraintLine(line)) {
                continue;
            }
            String[] tokens = line.split("\\s+", 3);
            if (tokens.length < 2) {
                continue;
            }
            String colName = stripQualifierAndQuotes(tokens[0]);
            String rest = line.substring(tokens[0].length()).trim();
            String typeToken = extractTypeToken(rest);
            SqlTypeMapper.MappedJavaType mapped = SqlTypeMapper.mapBySqlTypeName(typeToken);
            String upperLine = line.toUpperCase(Locale.ROOT);
            boolean inlinePk = upperLine.contains("PRIMARY KEY");
            boolean isPk = inlinePk || pkCols.contains(colName.toLowerCase(Locale.ROOT));
            boolean nullable = !isPk && !upperLine.contains("NOT NULL");
            int maxLen = 0;
            Matcher lenMatcher = VARCHAR_LEN.matcher(typeToken);
            if (lenMatcher.find()) {
                maxLen = Integer.parseInt(lenMatcher.group(1));
            }
            String colComment = extractComment(line);
            result.add(new ColumnModel(
                    colName,
                    namingStrategy.columnToFieldName(colName),
                    mapped.javaType(),
                    mapped.javaImport(),
                    isPk,
                    nullable,
                    maxLen,
                    colComment));
        }
        return result;
    }

    private static String extractTypeToken(String rest) {
        int parenDepth = 0;
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '(') {
                parenDepth++;
            } else if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
            } else if (Character.isWhitespace(c) && parenDepth == 0) {
                String head = rest.substring(0, i);
                String tailUpper = rest.substring(i).trim().toUpperCase(Locale.ROOT);
                if (tailUpper.startsWith("WITH TIME ZONE")) {
                    return head + " WITH TIME ZONE";
                }
                return head;
            }
        }
        return rest;
    }

    private static boolean isTableConstraintLine(String line) {
        String upper = line.toUpperCase(Locale.ROOT);
        return upper.startsWith("PRIMARY KEY")
                || upper.startsWith("UNIQUE ")
                || upper.startsWith("KEY ")
                || upper.startsWith("INDEX ")
                || upper.startsWith("CONSTRAINT ")
                || upper.startsWith("FOREIGN KEY");
    }

    private static List<String> splitTopLevelComma(String body) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean inQuote = false;
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (ch == '\'' && (i == 0 || body.charAt(i - 1) != '\\')) {
                inQuote = !inQuote;
            } else if (!inQuote) {
                if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth = Math.max(0, depth - 1);
                } else if (ch == ',' && depth == 0) {
                    parts.add(body.substring(start, i));
                    start = i + 1;
                }
            }
        }
        if (start < body.length()) {
            parts.add(body.substring(start));
        }
        return parts;
    }

    private static String extractComment(String text) {
        if (text == null) {
            return "";
        }
        Matcher m = COMMENT_EXTRACT.matcher(text);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String stripQualifierAndQuotes(String raw) {
        String trimmed = raw.trim();
        int dot = trimmed.lastIndexOf('.');
        if (dot >= 0) {
            trimmed = trimmed.substring(dot + 1);
        }
        return trimmed.replace("`", "").replace("\"", "").trim();
    }
}
