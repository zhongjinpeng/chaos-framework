package com.chaos.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.codegen.naming.DefaultNamingStrategy;
import com.chaos.codegen.schema.JdbcSchemaInspector;
import com.chaos.codegen.schema.SqlDdlSchemaParser;
import com.chaos.codegen.schema.TableModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link CodeGenerator}、{@link JdbcSchemaInspector}、{@link SqlDdlSchemaParser} 与防覆盖合并全链路单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class CodeGeneratorTest {

    private static final String SAMPLE_DDL = """
            CREATE TABLE t_trade_order (
                id BIGINT PRIMARY KEY COMMENT '订单主键',
                order_no VARCHAR(64) NOT NULL COMMENT '订单编号',
                total_amount DECIMAL(18, 2) NOT NULL COMMENT '订单总金额',
                remark VARCHAR(255) NULL COMMENT '买家备注',
                tenant_id VARCHAR(64) NOT NULL COMMENT '租户ID',
                version BIGINT NOT NULL COMMENT '乐观锁版本',
                created_by VARCHAR(64) NOT NULL COMMENT '创建人',
                created_at TIMESTAMP NOT NULL COMMENT '创建时间',
                updated_by VARCHAR(64) NOT NULL COMMENT '更新人',
                updated_at TIMESTAMP NOT NULL COMMENT '更新时间',
                deleted INT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记'
            ) COMMENT='交易订单';
            """;

    @TempDir
    Path tempDir;

    @Test
    void shouldGenerateDddArtifactsPreserveManualCodeAndSupportDryRunDiff() throws Exception {
        List<TableModel> tables = new SqlDdlSchemaParser(new DefaultNamingStrategy()).parse(SAMPLE_DDL);
        assertThat(tables).hasSize(1);
        TableModel orderTable = tables.get(0);
        assertThat(orderTable.entityName()).isEqualTo("TradeOrder");
        assertThat(orderTable.hasVersionColumn()).isTrue();
        assertThat(orderTable.hasTenantColumn()).isTrue();

        CodeGenerator generator = new CodeGenerator();
        Path projectDir = tempDir.resolve("ddd-project");
        GenerationRequest firstRun = new GenerationRequest(
                projectDir,
                "com.acme.trade",
                "Michael",
                ArchitectureStyle.DDD,
                Set.of(ArtifactKind.ALL, ArtifactKind.API),
                OverwritePolicy.PRESERVE_REGIONS,
                false,
                null,
                new DefaultNamingStrategy(),
                tables, null);

        GenerationResult result = generator.generate(firstRun);
        assertThat(result.artifacts()).hasSizeGreaterThanOrEqualTo(16);

        // 1. 聚合根包含 create 领域事件注册、update 状态变更与 markPersisted 事件主键回填
        Path aggregatePath = projectDir.resolve("src/main/java/com/acme/trade/domain/model/tradeorder/TradeOrder.java");
        assertThat(aggregatePath).exists();
        String originalAggregate = Files.readString(aggregatePath, StandardCharsets.UTF_8);
        assertThat(originalAggregate)
                .contains("package com.acme.trade.domain.model.tradeorder;")
                .contains("@author Michael")
                .contains("aggregate.registerEvent(TradeOrderCreatedEvent.of(")
                .contains("public void update(")
                .contains("createdEvent.withAggregateId(String.valueOf(id))");

        // 2. 领域事件、聚合写仓储（无分页）、应用层读端口、读写适配器、应用层与控制器完整 CRUD 闭环
        Path createdEventPath = projectDir.resolve("src/main/java/com/acme/trade/domain/event/TradeOrderCreatedEvent.java");
        assertThat(Files.readString(createdEventPath, StandardCharsets.UTF_8))
                .contains("implements DomainEvent")
                .contains("public static TradeOrderCreatedEvent of(");

        Path repoPath = projectDir.resolve("src/main/java/com/acme/trade/domain/repository/TradeOrderRepository.java");
        assertThat(Files.readString(repoPath, StandardCharsets.UTF_8))
                .contains("package com.acme.trade.domain.repository;")
                .contains("public interface TradeOrderRepository extends Repository<TradeOrder, Long>")
                .doesNotContain("PageResult")
                .doesNotContain("PageQuery")
                .doesNotContain("deleteById");

        Path repoImplPath = projectDir.resolve(
                "src/main/java/com/acme/trade/infrastructure/persistence/repository/TradeOrderRepositoryImpl.java");
        assertThat(Files.readString(repoImplPath, StandardCharsets.UTF_8))
                .contains("public void remove(TradeOrder aggregate)")
                .contains("CommonErrorCode.CONFLICT")
                .contains("// @chaos-preserve-start:custom-imports")
                .doesNotContain("PageResult")
                .doesNotContain("deleteById(Long id)");

        Path queryRepoPath = projectDir.resolve(
                "src/main/java/com/acme/trade/application/port/TradeOrderQueryRepository.java");
        assertThat(Files.readString(queryRepoPath, StandardCharsets.UTF_8))
                .contains("package com.acme.trade.application.port;")
                .contains("public interface TradeOrderQueryRepository {")
                .contains("Optional<TradeOrderResult> findResultById(Long id);")
                .contains("PageResult<TradeOrderResult> page(TradeOrderPageQuery query);")
                .contains("// @chaos-preserve-start:custom-imports")
                .contains("// @chaos-preserve-start:query-methods");

        Path queryRepoImplPath = projectDir.resolve(
                "src/main/java/com/acme/trade/infrastructure/persistence/repository/TradeOrderQueryRepositoryImpl.java");
        assertThat(Files.readString(queryRepoImplPath, StandardCharsets.UTF_8))
                .contains("public class TradeOrderQueryRepositoryImpl implements TradeOrderQueryRepository {")
                .contains("public PageResult<TradeOrderResult> page(TradeOrderPageQuery query)")
                .contains("PageResults.from(resultPage, TradeOrderConverter::toResult)")
                .contains("// @chaos-preserve-start:query-methods");

        Path appServicePath = projectDir.resolve(
                "src/main/java/com/acme/trade/application/service/TradeOrderApplicationService.java");
        assertThat(Files.readString(appServicePath, StandardCharsets.UTF_8))
                .contains("package com.acme.trade.application.service;")
                .contains("private final TradeOrderQueryRepository tradeOrderQueryRepository;")
                .contains("return tradeOrderQueryRepository.page(query);")
                .contains("public TradeOrderResult create(CreateTradeOrderCommand command)")
                .contains("public TradeOrderResult update(UpdateTradeOrderCommand command)")
                .contains("public void delete(Long id)")
                .contains("public PageResult<TradeOrderResult> page(TradeOrderPageQuery query)");

        Path controllerPath = projectDir.resolve(
                "src/main/java/com/acme/trade/interfaces/rest/TradeOrderController.java");
        assertThat(Files.readString(controllerPath, StandardCharsets.UTF_8))
                .contains("@PostMapping(\"/create\")")
                .contains("@PostMapping(\"/update\")")
                .contains("@PostMapping(\"/delete\")")
                .contains("@GetMapping(\"/detail\")")
                .contains("@GetMapping(\"/page\")");

        // 3. PO 审计自动填充与逻辑删除注解齐全
        Path poPath = projectDir.resolve(
                "src/main/java/com/acme/trade/infrastructure/persistence/po/TradeOrderPO.java");
        String poContent = Files.readString(poPath, StandardCharsets.UTF_8);
        assertThat(poContent)
                .contains("@TableId(type = IdType.ASSIGN_ID)")
                .contains("@Version")
                .contains("@TableField(fill = FieldFill.INSERT)")
                .contains("@TableField(fill = FieldFill.INSERT_UPDATE)")
                .contains("@TableLogic");

        // 4. DDD Mapper XML 与自定义 SQL 保护区
        Path mapperXmlPath = projectDir.resolve("src/main/resources/mapper/TradeOrderMapper.xml");
        assertThat(Files.readString(mapperXmlPath, StandardCharsets.UTF_8))
                .contains("namespace=\"com.acme.trade.infrastructure.persistence.mapper.TradeOrderMapper\"")
                .contains("<!-- @chaos-preserve-start:custom-sql -->");

        // 模拟开发者在保护区内写入自定义业务方法
        String customized = originalAggregate.replace(
                "// @chaos-preserve-start:domain-methods\n    // @chaos-preserve-end:domain-methods",
                "// @chaos-preserve-start:domain-methods\n    public boolean isLargeOrder() { return true; }\n    // @chaos-preserve-end:domain-methods");
        Files.writeString(aggregatePath, customized, StandardCharsets.UTF_8);

        // 二次重生成时必须完整保留保护区内的手工代码
        List<TableModel> evolvedTables = new SqlDdlSchemaParser().parse(
                SAMPLE_DDL.replace("remark VARCHAR(255)", "buyer_note VARCHAR(512)"));
        GenerationResult dryRunResult = generator.generate(new GenerationRequest(
                projectDir,
                "com.acme.trade",
                "Michael",
                ArchitectureStyle.DDD,
                Set.of(ArtifactKind.ENTITY),
                OverwritePolicy.PRESERVE_REGIONS,
                true,
                null,
                new DefaultNamingStrategy(),
                evolvedTables, null));
        assertThat(dryRunResult.combinedDiff()).contains("+    private String buyerNote;");
        // dry-run 不得修改磁盘文件
        assertThat(Files.readString(aggregatePath, StandardCharsets.UTF_8)).doesNotContain("buyerNote");

        // 真实落盘重生成后，新字段与手工保护区方法同时存在
        generator.generate(new GenerationRequest(
                projectDir,
                "com.acme.trade",
                "Michael",
                ArchitectureStyle.DDD,
                Set.of(ArtifactKind.ENTITY),
                OverwritePolicy.PRESERVE_REGIONS,
                false,
                null,
                new DefaultNamingStrategy(),
                evolvedTables, null));
        String merged = Files.readString(aggregatePath, StandardCharsets.UTF_8);
        assertThat(merged).contains("public boolean isLargeOrder()");
        assertThat(merged).contains("private String buyerNote;");
    }

    @Test
    void shouldInspectLiveJdbcDatabaseAndGenerateLayeredCrudMatchingFourTierConventions() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:codegen_test;MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(jdbcUrl, "sa", "");
                Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE biz_product_category (
                        id BIGINT PRIMARY KEY,
                        category_name VARCHAR(128) NOT NULL,
                        sort_order INT NOT NULL,
                        enabled BOOLEAN NOT NULL,
                        created_at TIMESTAMP NOT NULL,
                        updated_at TIMESTAMP NOT NULL,
                        deleted INT NOT NULL
                    )
                    """);
            List<TableModel> tables = new JdbcSchemaInspector().inspectTables(conn, List.of("biz_product_category"));
            assertThat(tables).hasSize(1);
            assertThat(tables.get(0).entityName()).isEqualTo("ProductCategory");

            Path outDir = tempDir.resolve("layered-project");
            GenerationResult res = new CodeGenerator().generate(new GenerationRequest(
                    outDir,
                    "com.acme.catalog",
                    "Michael",
                    ArchitectureStyle.LAYERED,
                    Set.of(ArtifactKind.ALL),
                    OverwritePolicy.PRESERVE_REGIONS,
                    false,
                    null,
                    new DefaultNamingStrategy(),
                    tables, null));

            assertThat(res.artifacts()).hasSize(10);

            // 验证严格对齐 LayeredArchitectureAssertions 包路径（model/dto 与 model/vo，旧 dto/ 与 vo/ 不存在）
            assertThat(outDir.resolve("src/main/java/com/acme/catalog/dto")).doesNotExist();
            assertThat(outDir.resolve("src/main/java/com/acme/catalog/vo")).doesNotExist();
            assertThat(outDir.resolve("src/main/java/com/acme/catalog/model/dto/ProductCategoryDTO.java")).exists();
            assertThat(outDir.resolve("src/main/java/com/acme/catalog/model/dto/UpdateProductCategoryDTO.java")).exists();
            assertThat(outDir.resolve("src/main/java/com/acme/catalog/model/query/ProductCategoryPageQuery.java")).exists();
            assertThat(outDir.resolve("src/main/java/com/acme/catalog/model/vo/ProductCategoryVO.java")).exists();

            // 验证 Entity 审计填充与软删除注解
            String entitySource = Files.readString(
                    outDir.resolve("src/main/java/com/acme/catalog/entity/ProductCategoryEntity.java"),
                    StandardCharsets.UTF_8);
            assertThat(entitySource)
                    .contains("@TableField(fill = FieldFill.INSERT)")
                    .contains("@TableField(fill = FieldFill.INSERT_UPDATE)")
                    .contains("@TableLogic");

            // 验证 Service / ServiceImpl / Controller 完整 CRUD + 分页闭环，且 Controller 不直接依赖 Entity 或 Mapper
            String controllerSource = Files.readString(
                    outDir.resolve("src/main/java/com/acme/catalog/controller/ProductCategoryController.java"),
                    StandardCharsets.UTF_8);
            assertThat(controllerSource)
                    .contains("@RequestMapping(\"/api/product-categories\")")
                    .contains("@PostMapping(\"/create\")")
                    .contains("@PostMapping(\"/update\")")
                    .contains("@GetMapping(\"/detail\")")
                    .contains("@GetMapping(\"/page\")")
                    .contains("@PostMapping(\"/delete\")")
                    .doesNotContain(".entity.")
                    .doesNotContain(".mapper.");

            String serviceImplSource = Files.readString(
                    outDir.resolve("src/main/java/com/acme/catalog/service/impl/ProductCategoryServiceImpl.java"),
                    StandardCharsets.UTF_8);
            assertThat(serviceImplSource)
                    .contains("public ProductCategoryVO update(UpdateProductCategoryDTO dto)")
                    .contains("public PageResult<ProductCategoryVO> page(ProductCategoryPageQuery query)");

            // 验证 Mapper.xml 生成及 XML 保护区重生成合并
            Path mapperXml = outDir.resolve("src/main/resources/mapper/ProductCategoryMapper.xml");
            String xmlContent = Files.readString(mapperXml, StandardCharsets.UTF_8);
            assertThat(xmlContent)
                    .contains("namespace=\"com.acme.catalog.mapper.ProductCategoryMapper\"")
                    .contains("type=\"com.acme.catalog.entity.ProductCategoryEntity\"")
                    .contains("<sql id=\"Base_Column_List\">");

            String customXml = xmlContent.replace(
                    "<!-- @chaos-preserve-start:custom-sql -->\n    <!-- @chaos-preserve-end:custom-sql -->",
                    "<!-- @chaos-preserve-start:custom-sql -->\n    <select id=\"countEnabled\" resultType=\"long\">SELECT COUNT(1) FROM biz_product_category</select>\n    <!-- @chaos-preserve-end:custom-sql -->");
            Files.writeString(mapperXml, customXml, StandardCharsets.UTF_8);

            // 自定义模板覆盖测试
            Path tplDir = tempDir.resolve("custom-tpl");
            Files.createDirectories(tplDir.resolve("layered"));
            Files.writeString(
                    tplDir.resolve("layered/Entity.java.tpl"),
                    "// CustomTpl:{{entityName}} by {{author}}\npackage {{basePackage}}.entity;\npublic class {{entityName}}Entity {}\n",
                    StandardCharsets.UTF_8);

            new CodeGenerator().generate(new GenerationRequest(
                    outDir,
                    "com.acme.catalog",
                    "Michael",
                    ArchitectureStyle.LAYERED,
                    Set.of(ArtifactKind.ENTITY, ArtifactKind.MAPPER),
                    OverwritePolicy.PRESERVE_REGIONS,
                    false,
                    tplDir,
                    new DefaultNamingStrategy(),
                    tables, null));

            assertThat(Files.readString(
                    outDir.resolve("src/main/java/com/acme/catalog/entity/ProductCategoryEntity.java"),
                    StandardCharsets.UTF_8)).contains("// CustomTpl:ProductCategory by Michael");
            assertThat(Files.readString(mapperXml, StandardCharsets.UTF_8))
                    .contains("<select id=\"countEnabled\"");
        }
    }

    @Test
    void everyArtifactKindShouldBeOverridableByCustomTemplate() throws Exception {
        List<TableModel> tables = new SqlDdlSchemaParser().parse(SAMPLE_DDL);
        Path tplDir = tempDir.resolve("tpl");
        Files.createDirectories(tplDir.resolve("ddd"));
        Files.writeString(tplDir.resolve("ddd/Controller.java.tpl"),
                "// custom controller for {{entityName}} at /api/{{restPath}} pk={{pkField}}:{{pkType}}\n",
                StandardCharsets.UTF_8);
        Path out = tempDir.resolve("override-project");

        new CodeGenerator().generate(new GenerationRequest(
                out, "com.acme.trade", "Michael", ArchitectureStyle.DDD, Set.of(ArtifactKind.ALL),
                OverwritePolicy.OVERWRITE, false, tplDir, new DefaultNamingStrategy(), tables, null));

        assertThat(Files.readString(out.resolve("src/main/java/com/acme/trade/interfaces/rest/TradeOrderController.java"),
                StandardCharsets.UTF_8))
                .isEqualTo("// custom controller for TradeOrder at /api/trade-orders pk=id:Long\n");
        // 未提供模板的产物仍使用内置渲染
        assertThat(Files.readString(out.resolve("src/main/java/com/acme/trade/domain/model/tradeorder/TradeOrder.java"),
                StandardCharsets.UTF_8)).contains("class TradeOrder");
    }

    @Test
    void shouldRecognizeColumnMetadataTagsGeneratePageQueryFiltersAndEmitUnitTests() throws Exception {
        String taggedDdl = """
                CREATE TABLE biz_customer_profile (
                    id BIGINT PRIMARY KEY COMMENT '客户ID',
                    customer_name VARCHAR(64) NOT NULL COMMENT '客户名称',
                    order_status VARCHAR(32) NOT NULL COMMENT '订单状态 @dict(order_status)',
                    mobile VARCHAR(128) NOT NULL COMMENT '联系电话 @sensitive(PHONE) @encrypted',
                    mobile_index VARCHAR(64) NOT NULL COMMENT '电话盲索引 @blindIndex(mobile)',
                    tenant_id VARCHAR(64) NOT NULL COMMENT '租户ID',
                    deleted INT NOT NULL DEFAULT 0 COMMENT '逻辑删除'
                ) COMMENT='客户档案';
                """;
        List<TableModel> tables = new SqlDdlSchemaParser().parse(taggedDdl);
        assertThat(tables).hasSize(1);
        TableModel table = tables.get(0);

        CodeGenerator generator = new CodeGenerator();

        // 1. DDD 模式：PO 加密与盲索引、Response 字典与脱敏、PageQuery 筛选字段、ApplicationServiceTest
        Path dddOut = tempDir.resolve("tagged-ddd");
        generator.generate(new GenerationRequest(
                dddOut, "com.acme.crm", "Michael", ArchitectureStyle.DDD,
                Set.of(ArtifactKind.ALL, ArtifactKind.TEST), OverwritePolicy.PRESERVE_REGIONS,
                false, null, new DefaultNamingStrategy(), tables, null));

        String poSource = Files.readString(
                dddOut.resolve("src/main/java/com/acme/crm/infrastructure/persistence/po/CustomerProfilePO.java"),
                StandardCharsets.UTF_8);
        assertThat(poSource)
                .contains("@TableName(value = \"biz_customer_profile\", autoResultMap = true)")
                .contains("@TableField(typeHandler = EncryptedStringTypeHandler.class)")
                .contains("super(\"biz_customer_profile\", \"")
                .contains("@BlindIndex(sourceField = \"mobile\")");

        String mapperXml = Files.readString(
                dddOut.resolve("src/main/resources/mapper/CustomerProfileMapper.xml"),
                StandardCharsets.UTF_8);
        assertThat(mapperXml)
                .contains("typeHandler=\"com.chaos.mybatis.crypto.EncryptedStringTypeHandler\"");

        String responseSource = Files.readString(
                dddOut.resolve("src/main/java/com/acme/crm/interfaces/rest/response/CustomerProfileResponse.java"),
                StandardCharsets.UTF_8);
        assertThat(responseSource)
                .contains("import com.chaos.core.dict.Dict;")
                .contains("import com.chaos.core.sensitive.Sensitive;")
                .contains("import com.chaos.core.sensitive.SensitiveStrategy;")
                .contains("@Dict(\"order_status\")")
                .contains("@Sensitive(SensitiveStrategy.MOBILE)")
                .doesNotContain("mobileIndex");

        String dddPageQuery = Files.readString(
                dddOut.resolve("src/main/java/com/acme/crm/application/query/CustomerProfilePageQuery.java"),
                StandardCharsets.UTF_8);
        assertThat(dddPageQuery)
                .contains("String customerName")
                .contains("String orderStatus")
                .doesNotContain("String mobile,")
                .doesNotContain("mobileIndex")
                .contains("public CustomerProfilePageQuery(long current, long size)");

        Path dddTestPath = dddOut.resolve(
                "src/test/java/com/acme/crm/application/service/CustomerProfileApplicationServiceTest.java");
        assertThat(dddTestPath).exists();
        assertThat(Files.readString(dddTestPath, StandardCharsets.UTF_8))
                .contains("class CustomerProfileApplicationServiceTest")
                .contains("shouldCreateAndPublishDomainEvents")
                .contains("// @chaos-preserve-start:custom-imports")
                .contains("// @chaos-preserve-start:custom-tests");

        // 2. LAYERED 模式：Entity 加密与盲索引、VO 字典与脱敏、ServiceImpl 分页筛选条件、ServiceImplTest
        Path layeredOut = tempDir.resolve("tagged-layered");
        generator.generate(new GenerationRequest(
                layeredOut, "com.acme.crm", "Michael", ArchitectureStyle.LAYERED,
                Set.of(ArtifactKind.ALL, ArtifactKind.TEST), OverwritePolicy.PRESERVE_REGIONS,
                false, null, new DefaultNamingStrategy(), tables, null));

        String voSource = Files.readString(
                layeredOut.resolve("src/main/java/com/acme/crm/model/vo/CustomerProfileVO.java"),
                StandardCharsets.UTF_8);
        assertThat(voSource)
                .contains("@Dict(\"order_status\")")
                .contains("@Sensitive(SensitiveStrategy.MOBILE)");

        String serviceImplSource = Files.readString(
                layeredOut.resolve("src/main/java/com/acme/crm/service/impl/CustomerProfileServiceImpl.java"),
                StandardCharsets.UTF_8);
        assertThat(serviceImplSource)
                .contains("wrapper.like(query.customerName() != null && !query.customerName().isBlank()")
                .contains("wrapper.eq(query.orderStatus() != null && !query.orderStatus().isBlank()");

        Path layeredTestPath = layeredOut.resolve(
                "src/test/java/com/acme/crm/service/CustomerProfileServiceImplTest.java");
        assertThat(layeredTestPath).exists();
        assertThat(Files.readString(layeredTestPath, StandardCharsets.UTF_8))
                .contains("class CustomerProfileServiceImplTest")
                .contains("shouldCreateAndReturnVo");
    }
}
