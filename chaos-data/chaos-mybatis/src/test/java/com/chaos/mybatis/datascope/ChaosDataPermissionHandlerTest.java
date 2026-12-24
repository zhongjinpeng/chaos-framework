package com.chaos.mybatis.datascope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.annotation.DbType;
import com.chaos.core.context.RequestContext;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.config.ChaosMybatisProperties.ScopeMapping;
import com.chaos.mybatis.config.ChaosMybatisProperties.StandardProvider;
import com.chaos.mybatis.config.ChaosMybatisProperties.StandardScopeType;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.api.datascope.DataScopeContext;
import com.chaos.security.api.datascope.DataScopeRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 数据权限 SQL 条件处理器与 {@link StandardDataScopeProvider} 测试。
 */
class ChaosDataPermissionHandlerTest {

    /**
     * 清理数据权限上下文。
     */
    @AfterEach
    void clearContext() {
        DataScopeContext.clear();
        RequestContext.clear();
    }

    /**
     * 访问"必须带数据权限"的表却没有声明数据权限：默认只告警不改 SQL，DENY 时追加永假条件；其他表与已声明的调用不受影响。
     */
    @Test
    void requiredTableWithoutDataScopeShouldWarnOrDeny() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.getDataScope().setRequiredTables(List.of("BIZ_ORDER"));
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(scope -> Optional.empty(), properties);

        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList")).isNull();

        properties.getDataScope().setMissingScopeBehavior(ChaosMybatisProperties.MissingScopeBehavior.DENY);
        assertThat(handler.getSqlSegment(new Table("`biz_order`"), null, "OrderMapper.selectList").toString())
                .isEqualTo("1 = 0");
        assertThat(handler.getSqlSegment(new Table("biz_customer"), null, "CustomerMapper.selectList")).isNull();

        DataScopeContext.set("dept");
        ChaosDataPermissionHandler unrestricted = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.all()), properties);
        assertThat(unrestricted.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList")).isNull();
    }

    /**
     * 默认策略下空权限条件应追加永假条件，避免误放行。
     */
    @Test
    void emptyConditionShouldDenyByDefault() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(scope -> Optional.empty(), properties);
        DataScopeContext.set("dept");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo("1 = 0");
    }

    /**
     * 数据权限值中的单引号和反斜杠必须转义，不能改写 SQL。
     */
    @Test
    void conditionValuesShouldBeEscaped() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.in("dept_id", List.of("d1' OR '1'='1", "d2\\"))), properties);
        DataScopeContext.set("dept");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo("biz_order.dept_id IN ('d1'' OR ''1''=''1', 'd2\\\\')");
    }

    /**
     * 配置 IGNORE 后空权限条件保持原 SQL。
     */
    @Test
    void emptyConditionShouldIgnoreWhenConfigured() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.getDataScope().setEmptyConditionBehavior(ChaosMybatisProperties.EmptyConditionBehavior.IGNORE);
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(scope -> Optional.empty(), properties);
        DataScopeContext.set("dept");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression).isNull();
    }

    /**
     * 单字段 IN 条件应保持旧版本兼容。
     */
    @Test
    void shouldBuildInExpression() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.in("dept_id", List.of("100", "101"))),
                properties
        );
        DataScopeContext.set("dept");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo("biz_order.dept_id IN ('100', '101')");
    }

    /**
     * 新版 Provider 应收到当前主体、表名和 mappedStatementId。
     */
    @Test
    void providerShouldReceiveDataScopeRequest() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        AccessSubject subject = new AccessSubject(
                "1001",
                "alice",
                "tenant-a",
                Set.of("user"),
                Set.of(),
                Map.of()
        );
        DataScopeProvider provider = new DataScopeProvider() {
            @Override
            public Optional<DataScopeCondition> condition(String scope) {
                return Optional.empty();
            }

            @Override
            public Optional<DataScopeCondition> condition(DataScopeRequest request) {
                assertThat(request.scope()).isEqualTo("owner");
                assertThat(request.subject()).isEqualTo(subject);
                assertThat(request.tableName()).isEqualTo("biz_order");
                assertThat(request.mappedStatementId()).isEqualTo("OrderMapper.selectList");
                return Optional.of(DataScopeCondition.eq("owner_id", request.subject().userId()));
            }
        };
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(provider, properties);
        DataScopeContext.set(DataScopeRequest.of("owner", subject));

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo("biz_order.owner_id = '1001'");
    }

    /**
     * 等值条件应支持表别名。
     */
    @Test
    void shouldBuildEqExpressionWithAlias() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(new DataScopeCondition(List.of(DataScopeCondition.Rule.eq("o", "owner_id", "1001")))),
                properties
        );
        DataScopeContext.set("owner");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo("o.owner_id = '1001'");
    }

    /**
     * LIKE 条件应按 JSQLParser 表达式构建。
     */
    @Test
    void shouldBuildLikeExpression() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.like("region_code", "3301%")),
                properties
        );
        DataScopeContext.set("region");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo("biz_order.region_code LIKE '3301%' ESCAPE '!'");
    }

    /**
     * LIKE 值中的 {@code _}、中间的 {@code %} 和转义符必须按字面匹配，只有首尾 {@code %} 保留为通配符。
     */
    @Test
    void shouldEscapeLikeWildcardsInLiteralPart() {
        assertThat(ChaosDataPermissionHandler.likePattern("/org_a/dept_1/%")).isEqualTo("/org!_a/dept!_1/%");
        assertThat(ChaosDataPermissionHandler.likePattern("%/50%off!/%")).isEqualTo("%/50!%off!!/%");
        assertThat(ChaosDataPermissionHandler.likePattern("3301")).isEqualTo("3301");
        assertThat(ChaosDataPermissionHandler.likePattern("%%a_b%%")).isEqualTo("%%a!_b%%");
        assertThatThrownBy(() -> ChaosDataPermissionHandler.likePattern("%%"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * MySQL 与 PostgreSQL 方言下 LIKE 条件都应附带 ESCAPE 子句，并正确处理引号与反斜杠。
     */
    @Test
    void shouldBuildEscapedLikeExpressionPerDialect() {
        DataScopeContext.set("dept");
        ChaosMybatisProperties mysql = new ChaosMybatisProperties();
        mysql.setDbType(DbType.MYSQL);
        assertThat(likeHandler(mysql, "/org_a/o'k\\%").getSqlSegment(new Table("t"), null, "M.select").toString())
                .isEqualTo("t.dept_path LIKE '/org!_a/o''k\\\\%' ESCAPE '!'");

        ChaosMybatisProperties postgres = new ChaosMybatisProperties();
        postgres.setDbType(DbType.POSTGRE_SQL);
        assertThat(likeHandler(postgres, "/org_a/o'k%").getSqlSegment(new Table("t"), null, "M.select").toString())
                .isEqualTo("t.dept_path LIKE '/org!_a/o''k%' ESCAPE '!'");
        assertThatThrownBy(() -> likeHandler(postgres, "/a\\' OR 1=1 --%")
                        .getSqlSegment(new Table("t"), null, "M.select"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ChaosDataPermissionHandler likeHandler(ChaosMybatisProperties properties, String value) {
        return new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.like("dept_path", value)), properties);
    }

    /**
     * BETWEEN 条件应支持范围匹配。
     */
    @Test
    void shouldBuildBetweenExpression() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.between("created_month", "202601", "202612")),
                properties
        );
        DataScopeContext.set("month");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo("biz_order.created_month BETWEEN '202601' AND '202612'");
    }

    /**
     * 多字段规则应使用 AND 组合。
     */
    @Test
    void shouldCombineMultipleRulesWithAnd() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(new DataScopeCondition(List.of(
                        DataScopeCondition.Rule.in("dept_id", List.of("100", "101")),
                        DataScopeCondition.Rule.eq("owner_id", "1001")
                ))),
                properties
        );
        DataScopeContext.set("mixed");

        Expression expression = handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList");

        assertThat(expression.toString()).isEqualTo(
                "(biz_order.dept_id IN ('100', '101') AND biz_order.owner_id = '1001')"
        );
    }

    /**
     * PostgreSQL 方言下默认保持单引号字面量以兼容 VARCHAR 与 BIGINT 列；
     * 仅对显式加入 {@code numeric-columns} 的列在纯整数条件下输出数值字面量（LongValue）。
     */
    @Test
    void shouldEmitNumericLiteralsOnPostgreSqlOnlyForConfiguredNumericColumns() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.setDbType(DbType.POSTGRE_SQL);
        ChaosDataPermissionHandler defaultHandler = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.eq("created_by", "1001")),
                properties);
        DataScopeContext.set("self");
        assertThat(defaultHandler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.created_by = '1001'");

        properties.getDataScope().setNumericColumns(List.of("owner_id", "dept_id", "seq_no", "org_code", "dept_code", "region_code"));
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> switch (scope) {
                    case "eq_num" -> Optional.of(DataScopeCondition.eq("owner_id", "1001"));
                    case "in_num" -> Optional.of(DataScopeCondition.in("dept_id", List.of("100", "101")));
                    case "between_num" -> Optional.of(DataScopeCondition.between("seq_no", "10", "20"));
                    case "leading_zero" -> Optional.of(DataScopeCondition.eq("org_code", "0012"));
                    case "mixed_in" -> Optional.of(DataScopeCondition.in("dept_code", List.of("100", "D200")));
                    case "like_num" -> Optional.of(DataScopeCondition.like("region_code", "3301"));
                    default -> Optional.empty();
                },
                properties);

        DataScopeContext.set("eq_num");
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.owner_id = 1001");

        DataScopeContext.set("in_num");
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.dept_id IN (100, 101)");

        DataScopeContext.set("between_num");
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.seq_no BETWEEN 10 AND 20");

        DataScopeContext.set("leading_zero");
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.org_code = '0012'");

        DataScopeContext.set("mixed_in");
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.dept_code IN ('100', 'D200')");

        DataScopeContext.set("like_num");
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.region_code LIKE '3301' ESCAPE '!'");
    }

    /**
     * 内置 StandardDataScopeProvider 应支持 ALL、SELF、DEPT、DEPT_IN、角色最宽范围及缺失属性拒绝兜底。
     */
    @Test
    void standardDataScopeProviderShouldResolveRolesAttributesAndCustomMappings() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        properties.setDbType(DbType.POSTGRE_SQL);
        properties.getDataScope().setNumericColumns(List.of("org_id", "dept_id", "buyer_id"));
        StandardProvider config = properties.getDataScope().getStandardProvider();
        config.setRoleScopes(Map.of(
                "staff", StandardScopeType.SELF,
                "director", StandardScopeType.DEPT_IN));
        ScopeMapping orderMapping = new ScopeMapping();
        orderMapping.setTableAlias("o");
        orderMapping.setDeptColumn("org_id");
        orderMapping.setSelfColumn("buyer_id");
        config.setScopes(Map.of("order", orderMapping));

        StandardDataScopeProvider provider = new StandardDataScopeProvider(config);
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(provider, properties);

        // 1. 超级管理员角色：在 DENY 模式下显式放行 ALL（返回 null 增量条件，不产生 1 = 0）
        AccessSubject admin = new AccessSubject("1", "admin", "t1", Set.of("SUPER_ADMIN"), Set.of(), Map.of());
        DataScopeContext.set(DataScopeRequest.of("order", admin));
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList")).isNull();

        // 2. 多角色并存（staff + director）时取最宽范围 DEPT_IN，并应用 order 映射的表别名与 org_id 列
        AccessSubject manager = new AccessSubject(
                "1002",
                "bob",
                "t1",
                Set.of("staff", "director"),
                Set.of(),
                Map.of("deptIds", List.of(201L, 202L)));
        DataScopeContext.set(DataScopeRequest.of("order", manager));
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("o.org_id IN (201, 202)");

        // 3. 显式 DEPT 与主体属性驱动的 SELF
        AccessSubject deptUser = new AccessSubject(
                "1003", "carol", "t1", Set.of("user"), Set.of(), Map.of("deptId", "305"));
        DataScopeContext.set(DataScopeRequest.of("DEPT", deptUser));
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("biz_order.dept_id = 305");

        AccessSubject selfAttrUser = new AccessSubject(
                "1004", "dave", "t1", Set.of("user"), Set.of(), Map.of("dataScope", "SELF"));
        DataScopeContext.set(DataScopeRequest.of("order", selfAttrUser));
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("o.buyer_id = 1004");

        // 4. 缺失部门属性时 fail-closed 返回 1 = 0
        AccessSubject missingDeptUser = new AccessSubject(
                "1005", "eve", "t1", Set.of("user"), Set.of(), Map.of());
        DataScopeContext.set(DataScopeRequest.of("DEPT", missingDeptUser));
        assertThat(handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList").toString())
                .isEqualTo("1 = 0");
    }

    /**
     * 回归测试：存在原 WHERE 参数占位符时，getSqlSegment 只能返回增量条件或 null，不能复制原 WHERE。
     */
    @Test
    void shouldNotDuplicateExistingParameterizedWhereClause() throws Exception {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.eq("owner_id", "1001")),
                properties
        );
        Expression existingWhere = CCJSqlParserUtil.parseCondExpression("biz_order.id = ?");

        // 未开启 DataScopeContext 时必须返回 null，不能原样返回 existingWhere
        assertThat(handler.getSqlSegment(new Table("biz_order"), existingWhere, "OrderMapper.selectById")).isNull();

        // 开启 DataScopeContext 时只返回增量表达式，不包裹 existingWhere
        DataScopeContext.set("owner");
        Expression segment = handler.getSqlSegment(new Table("biz_order"), existingWhere, "OrderMapper.selectById");
        assertThat(segment.toString()).isEqualTo("biz_order.owner_id = '1001'");

        // 被忽略系统表（含反引号与 schema 前缀）返回 null
        properties.getDataScope().setIgnoreTablePrefixes(List.of("sys_"));
        assertThat(handler.getSqlSegment(new Table("public.`SYS_DICT`"), existingWhere, "DictMapper.select")).isNull();
    }

    /**
     * 非法字段名应直接拒绝，避免配置型 SQL 注入。
     */
    @Test
    void shouldRejectUnsafeColumnName() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();
        ChaosDataPermissionHandler handler = new ChaosDataPermissionHandler(
                scope -> Optional.of(DataScopeCondition.eq("dept_id;drop table user", "100")),
                properties
        );
        DataScopeContext.set("unsafe");

        assertThatThrownBy(() -> handler.getSqlSegment(new Table("biz_order"), null, "OrderMapper.selectList"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("非法");
    }
}
