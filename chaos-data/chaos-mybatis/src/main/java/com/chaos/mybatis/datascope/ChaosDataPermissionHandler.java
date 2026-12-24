package com.chaos.mybatis.datascope;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.handler.MultiDataPermissionHandler;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.sql.SqlLiterals;
import com.chaos.security.api.datascope.DataScopeContext;
import com.chaos.security.api.datascope.DataScopeRequest;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;

/**
 * 基于 MyBatis Plus 官方数据权限扩展点的 SQL 条件处理器。
 *
 * <p>字段名和别名按标识符白名单校验；条件值通过 {@link SqlLiterals} 按数据库方言转义后再生成字面量。
 * 默认输出单引号 SQL 字面量（PostgreSQL 会将未标注类型的字符串字面量隐式推导为 {@code bigint} 或 {@code varchar}，
 * 避免 {@code created_by} 等 {@code VARCHAR} 列遇到纯数字用户 ID 时触发 {@code character varying = integer} 异常）；
 * 仅当列名显式配置在 {@code chaos.mybatis.data-scope.numeric-columns} 且条件值全部为规范 64 位整数时，
 * 才在 PostgreSQL 同系方言下输出 {@link LongValue} 数值字面量。</p>
 *
 * <p>重要契约：MyBatis-Plus {@link MultiDataPermissionHandler#getSqlSegment} 只返回<strong>增量</strong>数据权限表达式
 * （未启用、显式 {@code ALL} 全量授权或忽略表时返回 {@code null}），由外层 {@code DataPermissionInterceptor} 自动以 {@code AND}
 * 拼接到原 {@code WHERE} 子句之后，严禁在此方法内重复返回或二次包裹原 {@code where} 表达式。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosDataPermissionHandler implements MultiDataPermissionHandler {

    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private static final Pattern CANONICAL_INTEGER_PATTERN = Pattern.compile("^-?(?:0|[1-9]\\d{0,18})$");

    /**
     * LIKE 转义符。选用 {@code !} 而不是反斜杠：反斜杠在 MySQL 字符串字面量中本身需要转义、在 PostgreSQL 中又受
     * {@code standard_conforming_strings} 影响，{@code ESCAPE '!'} 在 MySQL、PostgreSQL、H2、Oracle、SQL Server 中语义一致。
     */
    static final char LIKE_ESCAPE = '!';

    private static final org.slf4j.Logger LOGGER =
            org.slf4j.LoggerFactory.getLogger(ChaosDataPermissionHandler.class);

    private static final int MAX_REPORTED_MISSING_SCOPES = 1024;

    private final java.util.Set<String> reportedMissingScopes = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final DataScopeProvider dataScopeProvider;

    private final ChaosMybatisProperties properties;

    private final DbType effectiveDbType;

    /**
     * 创建数据权限处理器。
     */
    public ChaosDataPermissionHandler(DataScopeProvider dataScopeProvider, ChaosMybatisProperties properties) {
        this(dataScopeProvider, properties, properties == null ? DbType.MYSQL : properties.getDbType());
    }

    /**
     * 使用显式解析后的数据库方言创建数据权限处理器。
     *
     * @param dataScopeProvider 数据权限条件提供者
     * @param properties MyBatis 配置属性
     * @param effectiveDbType 实际生效的数据库类型
     */
    public ChaosDataPermissionHandler(
            DataScopeProvider dataScopeProvider,
            ChaosMybatisProperties properties,
            DbType effectiveDbType) {
        this.dataScopeProvider = Objects.requireNonNull(dataScopeProvider, "dataScopeProvider must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.effectiveDbType = effectiveDbType == null ? properties.getDbType() : effectiveDbType;
    }

    /**
     * 为指定表构造增量数据权限条件；不追加条件时返回 {@code null}。
     */
    @Override
    public Expression getSqlSegment(Table table, Expression where, String mappedStatementId) {
        if (!properties.getDataScope().isEnabled() || ignoreTable(table.getName())) {
            return null;
        }
        Optional<DataScopeRequest> currentRequest = DataScopeContext.currentRequest();
        if (currentRequest.isEmpty() || currentRequest.get().scope().isBlank()) {
            return missingScope(table, mappedStatementId);
        }
        DataScopeRequest request = currentRequest.get().withSql(mappedStatementId, normalizeTableName(table.getName()));
        Optional<DataScopeCondition> optionalCondition = dataScopeProvider.condition(request);
        if (optionalCondition.isEmpty() || optionalCondition.get().isEmpty()) {
            return emptyCondition();
        }
        DataScopeCondition condition = optionalCondition.get();
        if (condition.isUnrestricted()) {
            return null;
        }
        return buildExpression(table, condition);
    }

    /**
     * 构造数据权限表达式。
     */
    private Expression buildExpression(Table table, DataScopeCondition condition) {
        List<Expression> expressions = condition.rules().stream()
                .filter(rule -> !rule.isEmpty() && rule.operator() != DataScopeCondition.Operator.ALL)
                .map(rule -> buildRuleExpression(table, rule))
                .toList();
        if (expressions.isEmpty()) {
            return emptyCondition();
        }
        Expression expression = expressions.getFirst();
        for (int i = 1; i < expressions.size(); i++) {
            expression = new AndExpression(expression, expressions.get(i));
        }
        return expressions.size() > 1 ? new ParenthesedExpressionList<>(expression) : expression;
    }

    /**
     * 构造单条数据权限规则表达式。
     */
    private Expression buildRuleExpression(Table table, DataScopeCondition.Rule rule) {
        Column column = new Column(resolveTable(table, rule), safeIdentifier(rule.column()));
        boolean numericLiterals = shouldUseNumericLiteral(rule);
        return switch (rule.operator()) {
            case ALL -> throw new IllegalStateException("ALL rule should be handled as unrestricted");
            case EQ -> new EqualsTo(column, ruleLiteral(rule.values().getFirst(), numericLiterals));
            case IN -> new InExpression(
                    column,
                    new ParenthesedExpressionList<>(new ExpressionList<>(ruleLiterals(rule.values(), numericLiterals))));
            case LIKE -> {
                LikeExpression expression = new LikeExpression();
                expression.setLeftExpression(column);
                expression.setRightExpression(stringLiteral(likePattern(rule.values().getFirst())));
                expression.setEscape(stringLiteral(String.valueOf(LIKE_ESCAPE)));
                yield expression;
            }
            case BETWEEN -> {
                Between expression = new Between();
                expression.setLeftExpression(column);
                expression.setBetweenExpressionStart(ruleLiteral(rule.values().get(0), numericLiterals));
                expression.setBetweenExpressionEnd(ruleLiteral(rule.values().get(1), numericLiterals));
                yield expression;
            }
        };
    }

    private boolean shouldUseNumericLiteral(DataScopeCondition.Rule rule) {
        DbType dbType = effectiveDbType == null ? properties.getDbType() : effectiveDbType;
        if (dbType == null || !dbType.postgresqlSameType()) {
            return false;
        }
        if (rule.operator() == DataScopeCondition.Operator.LIKE
                || rule.operator() == DataScopeCondition.Operator.ALL) {
            return false;
        }
        List<String> numericColumns = properties.getDataScope().getNumericColumns();
        if (numericColumns == null || numericColumns.isEmpty()) {
            return false;
        }
        boolean matchedColumn = numericColumns.stream()
                .anyMatch(col -> col != null && col.trim().equalsIgnoreCase(rule.column()));
        if (!matchedColumn) {
            return false;
        }
        return !rule.values().isEmpty() && rule.values().stream().allMatch(ChaosDataPermissionHandler::isCanonicalLong);
    }

    private static boolean isCanonicalLong(String value) {
        if (value == null || !CANONICAL_INTEGER_PATTERN.matcher(value).matches()) {
            return false;
        }
        try {
            Long.parseLong(value);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /**
     * 解析字段所属表，优先使用规则别名，其次使用 SQL 中的表别名。
     */
    private Table resolveTable(Table table, DataScopeCondition.Rule rule) {
        String alias = rule.tableAlias();
        if (alias == null || alias.isBlank()) {
            return table;
        }
        return new Table(safeIdentifier(alias));
    }

    private List<Expression> ruleLiterals(List<String> values, boolean numericLiterals) {
        return values.stream().map(val -> ruleLiteral(val, numericLiterals)).toList();
    }

    private Expression ruleLiteral(String value, boolean numericLiteral) {
        if (numericLiteral) {
            return new LongValue(Long.parseLong(value));
        }
        return stringLiteral(value);
    }

    /**
     * 将 LIKE 规则值转换为带转义的匹配模式。
     *
     * <p>规则值约定：只有值<strong>开头和结尾</strong>连续的 {@code %} 被视为调用方声明的通配符
     * （如 {@code "3301%"} 前缀匹配、{@code "%/dept_a/%"} 包含匹配）；其余部分一律按字面匹配，
     * 其中的 {@code _}、{@code %} 以及转义符 {@code !} 都会加上 {@link #LIKE_ESCAPE} 前缀，
     * 避免部门路径、组织编码中的 {@code _} 被当成单字符通配符而扩大授权范围。不支持 {@code _} 单字符通配。</p>
     *
     * <p>没有任何字面部分的值（如 {@code "%"}）会匹配全部数据，属于配置错误，直接拒绝；需要全量放行时应返回
     * {@link DataScopeCondition#all()}。</p>
     */
    static String likePattern(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == '%') {
            start++;
        }
        while (end > start && value.charAt(end - 1) == '%') {
            end--;
        }
        if (start == end) {
            throw new IllegalArgumentException("数据权限 LIKE 条件必须包含字面部分: " + value);
        }
        StringBuilder builder = new StringBuilder(value.length() + 8);
        builder.append(value, 0, start);
        for (int i = start; i < end; i++) {
            char ch = value.charAt(i);
            if (ch == '%' || ch == '_' || ch == LIKE_ESCAPE) {
                builder.append(LIKE_ESCAPE);
            }
            builder.append(ch);
        }
        builder.append(value, end, value.length());
        return builder.toString();
    }

    /**
     * 按方言转义单个字符串值。
     */
    private Expression stringLiteral(String value) {
        DbType dbType = effectiveDbType == null ? properties.getDbType() : effectiveDbType;
        return SqlLiterals.stringValue(value, dbType);
    }

    /**
     * 校验字段名和别名，避免权限服务配置变成 SQL 注入入口。
     */
    private String safeIdentifier(String identifier) {
        if (identifier == null || !IDENTIFIER_PATTERN.matcher(identifier).matches()) {
            throw new IllegalArgumentException("数据权限字段或别名非法: " + identifier);
        }
        return identifier;
    }

    /**
     * 判断表是否忽略数据权限改写（自动去除反引号、双引号与 schema 前缀并忽略大小写）。
     */
    private boolean ignoreTable(String tableName) {
        String normalized = normalizeTableName(tableName).toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return true;
        }
        return properties.getDataScope().getIgnoreTables().stream()
                        .anyMatch(t -> t != null && normalized.equals(normalizeTableName(t).toLowerCase(Locale.ROOT)))
                || properties.getDataScope().getIgnoreTablePrefixes().stream()
                        .anyMatch(p -> p != null && !p.isBlank()
                                && normalized.startsWith(p.trim().toLowerCase(Locale.ROOT)));
    }

    private static String normalizeTableName(String rawName) {
        if (rawName == null) {
            return "";
        }
        String cleaned = rawName.trim();
        int dotIndex = cleaned.lastIndexOf('.');
        if (dotIndex >= 0 && dotIndex < cleaned.length() - 1) {
            cleaned = cleaned.substring(dotIndex + 1);
        }
        return cleaned.replace("`", "").replace("\"", "").trim();
    }

    /**
     * 数据权限条件为空时按配置选择忽略（返回 {@code null}）或拒绝（返回永假表达式 {@code 1 = 0}）。
     */
    /**
     * 没有声明数据权限的 SQL：访问"必须带数据权限"的表时告警或拒绝，其余表保持原 SQL。
     */
    private Expression missingScope(Table table, String mappedStatementId) {
        List<String> requiredTables = properties.getDataScope().getRequiredTables();
        if (requiredTables == null || requiredTables.isEmpty()) {
            return null;
        }
        String normalized = normalizeTableName(table.getName()).toLowerCase(Locale.ROOT);
        boolean required = requiredTables.stream()
                .anyMatch(name -> name != null && normalized.equals(normalizeTableName(name).toLowerCase(Locale.ROOT)));
        if (!required) {
            return null;
        }
        boolean deny = properties.getDataScope().getMissingScopeBehavior()
                == ChaosMybatisProperties.MissingScopeBehavior.DENY;
        String key = mappedStatementId + "|" + normalized;
        if (deny || (reportedMissingScopes.size() < MAX_REPORTED_MISSING_SCOPES && reportedMissingScopes.add(key))) {
            LOGGER.warn("SQL {} accesses table {} which requires a data scope, but no @DataScope is active; {}. "
                            + "Declare @DataScope on the calling method, or remove the table from "
                            + "chaos.mybatis.data-scope.required-tables",
                    mappedStatementId, normalized,
                    deny ? "the statement is restricted to no rows" : "the statement runs without data scope");
        }
        return deny ? new EqualsTo(new LongValue(1), new LongValue(0)) : null;
    }

    private Expression emptyCondition() {
        if (properties.getDataScope().getEmptyConditionBehavior()
                == ChaosMybatisProperties.EmptyConditionBehavior.IGNORE) {
            return null;
        }
        return new EqualsTo(new LongValue(1), new LongValue(0));
    }
}
