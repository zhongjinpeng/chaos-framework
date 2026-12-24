package com.chaos.codegen;

import static com.chaos.codegen.CodeGeneratorDddRenderers.*;
import static com.chaos.codegen.CodeGeneratorLayeredRenderers.*;
import static com.chaos.codegen.CodeGeneratorTestRenderers.*;
import static com.chaos.codegen.CodeGeneratorSupport.*;

import com.chaos.codegen.merge.GenerationManifest;
import com.chaos.codegen.merge.PreserveRegionMerger;
import com.chaos.codegen.naming.JavaNames;
import com.chaos.codegen.schema.ColumnModel;
import com.chaos.codegen.schema.TableModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 企业级多模式代码生成引擎。
 *
 * <p>同时支持 DDD 战术架构与传统四层 CRUD 架构（严格对齐 {@code DddArchitectureAssertions} 与
 * {@code LayeredArchitectureAssertions}），自动输出完整增删改查及 {@code PageQuery}/{@code PageResult} 分页链路、
 * 聚合创建领域事件、MyBatis-Plus 审计填充与逻辑删除注解、加密列/盲索引与字典/脱敏注解、MyBatis {@code Mapper.xml}、
 * Jakarta Validation 校验注解、SpringDoc OpenAPI（{@code @Tag}/{@code @Operation}/{@code @Schema}）文档注解、
 * {@code @RequireAccess} 权限控制、{@code @Idempotent} 写接口幂等保护、应用/服务层单元测试骨架
 * 以及 {@code @chaos-preserve-start}（含 {@code custom-imports}）手工扩展防覆盖保护区。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class CodeGenerator {

    static final int MAX_PAGE_QUERY_FILTERS = 6;

    /** 模板里可输出的 import 目标：普通的限定类名。 */
    static final Pattern JAVA_IMPORT = Pattern.compile("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*");

    /** 允许写进模板的 Java 类型写法：限定名、泛型、数组与通配符，不含任何能结束声明的字符。 */
    static final Pattern TEMPLATE_JAVA_TYPE = Pattern.compile("[A-Za-z_$][\\w$.<>\\[\\],? ]*");

    /**
     * 按生成请求执行单表或多表批量代码生成（{@code dryRun=true} 时仅返回内存预览与 Diff，不触碰文件系统）。
     *
     * @param request 代码生成配置与表结构集合
     * @return 生成结果与变更 Diff
     */
    public GenerationResult generate(GenerationRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        List<GeneratedArtifact> output = new ArrayList<>();
        GenerationManifest manifest = GenerationManifest.load(request.outputDir());
        for (TableModel table : request.tables()) {
            requireJavaIdentifiers(table);
            List<PlannedFile> planned = request.style() == ArchitectureStyle.DDD
                    ? planDddFiles(request, table)
                    : planLayeredFiles(request, table);
            if (request.artifactKinds().contains(ArtifactKind.API)) {
                planned.addAll(planApiContractFiles(request, table));
            }
            if (request.artifactKinds().contains(ArtifactKind.TEST)) {
                planned.addAll(planTestFiles(request, table));
            }
            Map<String, String> vars = templateVariables(request, table);
            for (PlannedFile file : planned) {
                output.add(processFile(request, manifest, file.relativePath(), render(request, file, vars, table)));
            }
        }
        if (!request.dryRun() && !output.isEmpty()) {
            manifest.save();
        }
        return new GenerationResult(request.dryRun(), output);
    }

    private GeneratedArtifact processFile(
            GenerationRequest request, GenerationManifest manifest, String relativePath, String content) {
        Path root = request.outputDir().toAbsolutePath().normalize();
        Path target = root.resolve(relativePath).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("Generated file escapes output directory: " + relativePath);
        }
        boolean exists = Files.exists(target);
        try {
            String existingContent = exists ? Files.readString(target, StandardCharsets.UTF_8) : "";
            if (exists && request.overwritePolicy() == OverwritePolicy.SKIP_EXISTING) {
                return new GeneratedArtifact(relativePath, existingContent, GeneratedArtifact.Action.SKIP, "");
            }
            // 保护区合并只保留标记内的代码：已有文件在保护区外有手工修改，或根本不是生成器创建的，
            // 合并都会丢失手工代码。此时拒绝写入并返回 CONFLICT，由调用方显式选择 OVERWRITE。
            if (exists
                    && request.overwritePolicy() == OverwritePolicy.PRESERVE_REGIONS
                    && !existingContent.equals(content)
                    && !manifest.isSafeToUpdate(relativePath, existingContent)) {
                String conflictDiff = PreserveRegionMerger.unifiedDiff(
                        relativePath, existingContent, content);
                return new GeneratedArtifact(
                        relativePath, existingContent, GeneratedArtifact.Action.CONFLICT, conflictDiff);
            }
            String merged = exists && request.overwritePolicy() == OverwritePolicy.PRESERVE_REGIONS
                    ? PreserveRegionMerger.merge(existingContent, content)
                    : content;
            if (exists && existingContent.equals(merged)) {
                if (!request.dryRun()) {
                    manifest.record(relativePath, merged);
                }
                return new GeneratedArtifact(relativePath, merged, GeneratedArtifact.Action.SKIP, "");
            }
            String diff = PreserveRegionMerger.unifiedDiff(relativePath, existingContent, merged);
            GeneratedArtifact.Action action = exists
                    ? GeneratedArtifact.Action.UPDATE
                    : GeneratedArtifact.Action.CREATE;
            if (!request.dryRun()) {
                Path parent = target.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(target, merged, StandardCharsets.UTF_8);
                manifest.record(relativePath, merged);
            }
            return new GeneratedArtifact(relativePath, merged, action, diff);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to process generated file " + relativePath, ex);
        }
    }

    /**
     * 实体名与字段名会拼进文件路径和源码，自定义 {@code TableModel}/命名策略也必须产出合法 Java 标识符。
     */
    static void requireJavaIdentifiers(TableModel table) {
        if (!JavaNames.isIdentifier(table.entityName())) {
            throw new IllegalArgumentException("Entity name '" + table.entityName() + "' of table "
                    + table.tableName() + " is not a valid Java identifier");
        }
        for (ColumnModel col : table.columns()) {
            if (!JavaNames.isIdentifier(col.fieldName())) {
                throw new IllegalArgumentException("Field name '" + col.fieldName() + "' of column "
                        + table.tableName() + "." + col.columnName() + " is not a valid Java identifier");
            }
        }
    }

    /**
     * 聚合根所在的包：{@code domain.model} 下一个聚合一个子包，聚合根和它的枚举、值对象放在一起，
     * 例如 {@code com.acme.trade.domain.model.tradeorder}。聚合名小写后是 Java 关键字时追加 {@code _}。
     */
    static String domainPackage(GenerationRequest req, String entity) {
        return req.basePackage() + ".domain.model." + aggregatePackageSegment(entity);
    }

    /**
     * 仓储接口所在的包：{@code domain.repository}。
     */
    static String repositoryPackage(GenerationRequest req) {
        return req.basePackage() + ".domain.repository";
    }

    /**
     * 领域事件所在的包：{@code domain.event}。
     */
    static String eventPackage(GenerationRequest req) {
        return req.basePackage() + ".domain.event";
    }

    /**
     * 应用服务所在的包：{@code application.service}。
     */
    static String applicationServicePackage(GenerationRequest req) {
        return req.basePackage() + ".application.service";
    }

    /**
     * 应用层端口所在的包：{@code application.port}，读侧查询仓储等由基础设施实现的接口放在这里。
     */
    static String applicationPortPackage(GenerationRequest req) {
        return req.basePackage() + ".application.port";
    }

    static String aggregatePackageSegment(String entity) {
        String segment = entity.toLowerCase(java.util.Locale.ROOT);
        return JavaNames.isReserved(segment) ? segment + "_" : segment;
    }

    private List<PlannedFile> planDddFiles(GenerationRequest req, TableModel table) {
        List<PlannedFile> files = new ArrayList<>();
        String pkgPath = "src/main/java/" + req.basePackage().replace('.', '/');
        String entity = table.entityName();

        if (req.includes(ArtifactKind.ENTITY)) {
            files.add(new PlannedFile(pkgPath + "/domain/model/" + aggregatePackageSegment(entity) + "/" + entity + ".java", "ddd/Aggregate.java.tpl",
                    () -> renderDddAggregate(req, table)));
            files.add(new PlannedFile(pkgPath + "/domain/event/" + entity + "CreatedEvent.java", "ddd/CreatedEvent.java.tpl",
                    () -> renderDddCreatedEvent(req, table)));
            files.add(new PlannedFile(pkgPath + "/domain/repository/" + entity + "Repository.java", "ddd/Repository.java.tpl",
                    () -> renderDddRepository(req, table)));
            files.add(new PlannedFile(pkgPath + "/infrastructure/persistence/po/" + entity + "PO.java", "ddd/PO.java.tpl",
                    () -> renderPersistenceObject(
                            req.basePackage() + ".infrastructure.persistence.po", entity + "PO", req.author(), table)));
        }
        if (req.includes(ArtifactKind.MAPPER)) {
            files.add(new PlannedFile(pkgPath + "/infrastructure/persistence/mapper/" + entity + "Mapper.java", "ddd/Mapper.java.tpl",
                    () -> renderMybatisMapper(
                            req.basePackage() + ".infrastructure.persistence.mapper",
                            req.basePackage() + ".infrastructure.persistence.po." + entity + "PO",
                            entity + "PO",
                            entity,
                            req.author())));
            files.add(new PlannedFile("src/main/resources/mapper/" + entity + "Mapper.xml", "ddd/Mapper.xml.tpl",
                    () -> renderMybatisMapperXml(
                            req.basePackage() + ".infrastructure.persistence.mapper." + entity + "Mapper",
                            req.basePackage() + ".infrastructure.persistence.po." + entity + "PO",
                            table)));
            files.add(new PlannedFile(pkgPath + "/infrastructure/persistence/converter/" + entity + "Converter.java", "ddd/Converter.java.tpl",
                    () -> renderDddConverter(req, table)));
            files.add(new PlannedFile(
                    pkgPath + "/infrastructure/persistence/repository/" + entity + "RepositoryImpl.java", "ddd/RepositoryImpl.java.tpl",
                    () -> renderDddRepositoryImpl(req, table)));
            files.add(new PlannedFile(
                    pkgPath + "/infrastructure/persistence/query/" + entity + "QueriesImpl.java",
                    "ddd/QueriesImpl.java.tpl",
                    () -> renderDddQueriesImpl(req, table)));
        }
        if (req.includes(ArtifactKind.DTO)) {
            files.add(new PlannedFile(pkgPath + "/application/command/Create" + entity + "Command.java", "ddd/CreateCommand.java.tpl",
                    () -> renderDddCreateCommand(req, table)));
            files.add(new PlannedFile(pkgPath + "/application/command/Update" + entity + "Command.java", "ddd/UpdateCommand.java.tpl",
                    () -> renderDddUpdateCommand(req, table)));
            files.add(new PlannedFile(pkgPath + "/application/query/" + entity + "PageQuery.java", "ddd/PageQuery.java.tpl",
                    () -> renderPageQuery(req.basePackage() + ".application.query", req.author(), table)));
            files.add(new PlannedFile(pkgPath + "/interfaces/rest/request/Create" + entity + "Request.java", "ddd/CreateRequest.java.tpl",
                    () -> renderValidatedRequestRecord(
                            req.basePackage() + ".interfaces.rest.request",
                            "Create" + entity + "Request",
                            table.comment() + "创建请求",
                            req.author(),
                            table,
                            false)));
            files.add(new PlannedFile(pkgPath + "/interfaces/rest/request/Update" + entity + "Request.java", "ddd/UpdateRequest.java.tpl",
                    () -> renderValidatedRequestRecord(
                            req.basePackage() + ".interfaces.rest.request",
                            "Update" + entity + "Request",
                            table.comment() + "更新请求",
                            req.author(),
                            table,
                            true)));
        }
        if (req.includes(ArtifactKind.VO)) {
            files.add(new PlannedFile(pkgPath + "/application/result/" + entity + "Result.java", "ddd/Result.java.tpl",
                    () -> renderDddResult(req, table)));
            files.add(new PlannedFile(pkgPath + "/interfaces/rest/response/" + entity + "Response.java", "ddd/Response.java.tpl",
                    () -> renderDddResponse(req, table)));
        }
        if (req.includes(ArtifactKind.SERVICE)) {
            files.add(new PlannedFile(pkgPath + "/application/port/" + entity + "Queries.java", "ddd/Queries.java.tpl",
                    () -> renderDddQueries(req, table)));
            files.add(new PlannedFile(pkgPath + "/application/service/" + entity + "ApplicationService.java", "ddd/ApplicationService.java.tpl",
                    () -> renderDddApplicationService(req, table)));
        }
        if (req.includes(ArtifactKind.CONTROLLER)) {
            files.add(new PlannedFile(pkgPath + "/interfaces/rest/" + entity + "Controller.java", "ddd/Controller.java.tpl",
                    () -> renderDddController(req, table)));
        }
        return files;
    }

    private List<PlannedFile> planLayeredFiles(GenerationRequest req, TableModel table) {
        List<PlannedFile> files = new ArrayList<>();
        String pkgPath = "src/main/java/" + req.basePackage().replace('.', '/');
        String entity = table.entityName();

        if (req.includes(ArtifactKind.ENTITY)) {
            files.add(new PlannedFile(pkgPath + "/entity/" + entity + "Entity.java", "layered/Entity.java.tpl",
                    () -> renderPersistenceObject(
                            req.basePackage() + ".entity", entity + "Entity", req.author(), table)));
        }
        if (req.includes(ArtifactKind.DTO)) {
            files.add(new PlannedFile(pkgPath + "/model/dto/" + entity + "DTO.java", "layered/DTO.java.tpl",
                    () -> renderValidatedRequestRecord(
                            req.basePackage() + ".model.dto",
                            entity + "DTO",
                            table.comment() + "写入参数",
                            req.author(),
                            table,
                            false)));
            files.add(new PlannedFile(pkgPath + "/model/dto/Update" + entity + "DTO.java", "layered/UpdateDTO.java.tpl",
                    () -> renderValidatedRequestRecord(
                            req.basePackage() + ".model.dto",
                            "Update" + entity + "DTO",
                            table.comment() + "更新参数",
                            req.author(),
                            table,
                            true)));
            files.add(new PlannedFile(pkgPath + "/model/query/" + entity + "PageQuery.java", "layered/PageQuery.java.tpl",
                    () -> renderPageQuery(req.basePackage() + ".model.query", req.author(), table)));
        }
        if (req.includes(ArtifactKind.VO)) {
            files.add(new PlannedFile(pkgPath + "/model/vo/" + entity + "VO.java", "layered/VO.java.tpl",
                    () -> renderLayeredVo(req, table)));
        }
        if (req.includes(ArtifactKind.MAPPER)) {
            files.add(new PlannedFile(pkgPath + "/mapper/" + entity + "Mapper.java", "layered/Mapper.java.tpl",
                    () -> renderMybatisMapper(
                            req.basePackage() + ".mapper",
                            req.basePackage() + ".entity." + entity + "Entity",
                            entity + "Entity",
                            entity,
                            req.author())));
            files.add(new PlannedFile("src/main/resources/mapper/" + entity + "Mapper.xml", "layered/Mapper.xml.tpl",
                    () -> renderMybatisMapperXml(
                            req.basePackage() + ".mapper." + entity + "Mapper",
                            req.basePackage() + ".entity." + entity + "Entity",
                            table)));
        }
        if (req.includes(ArtifactKind.SERVICE)) {
            files.add(new PlannedFile(pkgPath + "/service/" + entity + "Service.java", "layered/Service.java.tpl",
                    () -> renderLayeredService(req, table)));
            files.add(new PlannedFile(pkgPath + "/service/impl/" + entity + "ServiceImpl.java", "layered/ServiceImpl.java.tpl",
                    () -> renderLayeredServiceImpl(req, table)));
        }
        if (req.includes(ArtifactKind.CONTROLLER)) {
            files.add(new PlannedFile(pkgPath + "/controller/" + entity + "Controller.java", "layered/Controller.java.tpl",
                    () -> renderLayeredController(req, table)));
        }
        return files;
    }

    private List<PlannedFile> planApiContractFiles(GenerationRequest req, TableModel table) {
        String pkgPath = "src/main/java/" + req.basePackage().replace('.', '/');
        String entity = table.entityName();
        return List.of(
                new PlannedFile(pkgPath + "/api/dto/" + entity + "DTO.java", "api/DTO.java.tpl",
                        () -> renderApiDto(req, table)),
                new PlannedFile(pkgPath + "/api/client/" + entity + "ApiClient.java", "api/ApiClient.java.tpl",
                        () -> renderApiClient(req, table)));
    }

    private List<PlannedFile> planTestFiles(GenerationRequest req, TableModel table) {
        String testPkgPath = "src/test/java/" + req.basePackage().replace('.', '/');
        String entity = table.entityName();
        if (req.style() == ArchitectureStyle.DDD) {
            return List.of(new PlannedFile(
                    testPkgPath + "/application/service/" + entity + "ApplicationServiceTest.java",
                    "ddd/ApplicationServiceTest.java.tpl",
                    () -> renderDddApplicationServiceTest(req, table)));
        }
        return List.of(new PlannedFile(
                testPkgPath + "/service/" + entity + "ServiceImplTest.java",
                "layered/ServiceImplTest.java.tpl",
                () -> renderLayeredServiceImplTest(req, table)));
    }

    /**
     * 渲染对外 DTO：字段与表列一一对应，作为跨服务返回类型；与服务内部的 VO / Response 分开，内部调整不影响调用方。
     */
    static String renderApiDto(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        // 字段与服务端 VO / Response 一致（主键 + 业务字段），不暴露租户、逻辑删除等框架维护列。
        List<ColumnModel> columns = new ArrayList<>();
        columns.add(table.primaryKeyColumn());
        columns.addAll(editableColumns(table));
        StringBuilder sb = new StringBuilder("package ").append(req.basePackage()).append(".api.dto;\n\n");
        appendImports(sb, collectImports(columns));
        sb.append("/**\n * ").append(doc(table.comment())).append("对外数据传输对象，供其他服务通过 {@code ").append(entity)
                .append("ApiClient} 获取。\n *\n");
        for (ColumnModel col : columns) {
            sb.append(" * @param ").append(col.fieldName()).append(' ').append(doc(col.comment())).append('\n');
        }
        sb.append(" * @author ").append(req.author()).append("\n * @since 1.0.0\n */\n");
        sb.append("public record ").append(entity).append("DTO(\n");
        for (int i = 0; i < columns.size(); i++) {
            sb.append("        ").append(columns.get(i).javaType()).append(' ').append(columns.get(i).fieldName())
                    .append(i < columns.size() - 1 ? ",\n" : "\n");
        }
        sb.append(") {\n}\n");
        return sb.toString();
    }

    /**
     * 渲染 OpenFeign 客户端契约，与 {@code ChaosFeignResultDecoder} 配合自动解包服务端统一响应。
     */
    static String renderApiClient(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        String restPath = "/api/" + req.namingStrategy().entityToRestPath(entity);
        ColumnModel pk = table.primaryKeyColumn();
        return "package " + req.basePackage() + ".api.client;\n\n"
                + "import " + req.basePackage() + ".api.dto." + entity + "DTO;\n"
                + "import org.springframework.cloud.openfeign.FeignClient;\n"
                + "import org.springframework.web.bind.annotation.GetMapping;\n"
                + "import org.springframework.web.bind.annotation.RequestParam;\n"
                + "// @chaos-preserve-start:custom-imports\n"
                + "// @chaos-preserve-end:custom-imports\n\n"
                + "/**\n"
                + " * " + doc(table.comment()) + "对外 OpenFeign 客户端契约。\n"
                + " *\n"
                + " * <p>调用方引入 {@code chaos-cloud-starter} 后由 {@code ChaosFeignResultDecoder} 解包服务端统一响应，\n"
                + " * 服务端返回业务错误时由 {@code ChaosFeignErrorDecoder} 转换为异常。契约方法必须是抽象方法。</p>\n"
                + " *\n"
                + " * @author " + req.author() + "\n"
                + " * @since 1.0.0\n"
                + " */\n"
                + "@FeignClient(name = \"" + req.serviceName() + "\", contextId = \"" + lowerFirst(entity)
                + "ApiClient\", path = \"" + restPath + "\")\n"
                + "public interface " + entity + "ApiClient {\n\n"
                + "    /**\n"
                + "     * 查询" + doc(table.comment()) + "详情。\n"
                + "     *\n"
                + "     * @param id 主键\n"
                + "     * @return " + doc(table.comment()) + "\n"
                + "     */\n"
                + "    @GetMapping(\"/detail\")\n"
                + "    " + entity + "DTO getById(@RequestParam(\"id\") " + pk.javaType() + " id);\n\n"
                + "    // @chaos-preserve-start:custom-rpc-methods\n"
                + "    // @chaos-preserve-end:custom-rpc-methods\n"
                + "}\n";
    }

    /**
     * 渲染单个文件：自定义模板目录中存在同名模板时用模板渲染，否则使用内置渲染器。
     *
     * <p>模板按 {@code ddd/}、{@code layered/}、{@code api/} 加产物名组织（如 {@code ddd/Controller.java.tpl}），
     * 每一类产物都可单独覆盖；未提供的产物继续使用内置实现。变量以 {@code {{name}}} 引用。</p>
     *
     * <p>列循环：{@code {{#columns}} ... {{/columns}}} 遍历全部列，{@code {{#editableColumns}} ... {{/editableColumns}}}
     * 只遍历业务可编辑列（不含主键和框架维护的审计 / 租户 / 版本列）。区块内可用的列变量：
     * {@code columnName}（按字符串字面量转义）、{@code fieldName}、{@code fieldNameCapitalized}、{@code javaType}、
     * {@code javaImport}、{@code maxLength}、{@code columnComment}（按 Javadoc 转义）、
     * {@code columnCommentLiteral}（按字符串字面量转义）、{@code index}（从 0 开始）；
     * 开关：{@code first}、{@code last}、{@code primaryKey}、{@code nullable}，用 {@code {{#开关}}} 与
     * {@code {{^开关}}} 做条件输出，例如 {@code {{^last}}, {{/last}}} 输出分隔符。区块内仍可引用表级变量。
     * 语法细节见 {@link TemplateRenderer}。</p>
     *
     * <p>来自 DDL/JDBC 的注释与表名、列名不可信：{@code tableComment}、{@code columnComment} 已按 Javadoc 上下文转义，
     * {@code tableCommentLiteral}、{@code columnCommentLiteral}、{@code tableName}、{@code columnName} 已按 Java 字符串字面量
     * 转义，模板应在对应上下文中使用。变量值不会被再次当作模板解析。</p>
     */
    static String render(GenerationRequest req, PlannedFile planned, Map<String, String> vars,
            TableModel table) {
        if (req.customTemplateDir() != null) {
            Path candidate = req.customTemplateDir().resolve(planned.templateName());
            if (Files.isRegularFile(candidate)) {
                try {
                    return TemplateRenderer.render(
                            Files.readString(candidate, StandardCharsets.UTF_8), templateScope(vars, table));
                } catch (IOException ex) {
                    throw new IllegalStateException("Failed to read custom template " + candidate, ex);
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("Invalid custom template " + candidate + ": " + ex.getMessage(),
                            ex);
                }
            }
        }
        return planned.builtInRenderer().get();
    }

    /**
     * 构造自定义模板的渲染作用域：表级变量加 {@code columns}、{@code editableColumns} 两个列列表。
     */
    static TemplateRenderer.Scope templateScope(Map<String, String> vars, TableModel table) {
        Map<String, List<TemplateRenderer.Scope>> lists = new LinkedHashMap<>();
        lists.put("columns", columnScopes(table, table.columns()));
        lists.put("editableColumns", columnScopes(table, editableColumns(table)));
        return new TemplateRenderer.Scope(vars, Map.of(), lists);
    }

    static List<TemplateRenderer.Scope> columnScopes(TableModel table, List<ColumnModel> columns) {
        List<TemplateRenderer.Scope> scopes = new ArrayList<>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            ColumnModel column = columns.get(i);
            if (!TEMPLATE_JAVA_TYPE.matcher(column.javaType()).matches()) {
                throw new IllegalArgumentException("javaType '" + column.javaType() + "' of column "
                        + table.tableName() + "." + column.columnName() + " is not a valid Java type");
            }
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("columnName", escapeJava(column.columnName()));
            vars.put("fieldName", column.fieldName());
            vars.put("fieldNameCapitalized", upperFirst(column.fieldName()));
            vars.put("javaType", column.javaType());
            vars.put("javaImport", JAVA_IMPORT.matcher(column.javaImport()).matches() ? column.javaImport() : "");
            vars.put("maxLength", String.valueOf(column.maxLength()));
            vars.put("columnComment", doc(column.comment()));
            vars.put("columnCommentLiteral", escapeJava(column.comment()));
            vars.put("index", String.valueOf(i));
            Map<String, Boolean> flags = new LinkedHashMap<>();
            flags.put("first", i == 0);
            flags.put("last", i == columns.size() - 1);
            flags.put("primaryKey", column.primaryKey());
            flags.put("nullable", column.nullable());
            scopes.add(new TemplateRenderer.Scope(vars, flags, Map.of()));
        }
        return scopes;
    }

    /**
     * 单遍替换模板变量：只扫描模板原文一次，已替换进去的值不会再被当作模板解析。
     *
     * <p>逐个变量循环 {@code replace} 时，前一个变量的值里若含 {@code {{另一个变量}}}，会被后续循环按另一种转义规则
     * 再替换一次，表注释这类不可信输入可借此跳出 Javadoc 或字符串字面量上下文。未知变量保持原样输出。</p>
     */
    static String substitute(String template, Map<String, String> vars) {
        return TemplateRenderer.render(template, TemplateRenderer.Scope.ofVariables(vars));
    }

    static Map<String, String> templateVariables(GenerationRequest req, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        String entity = table.entityName();
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("basePackage", req.basePackage());
        vars.put("author", req.author());
        vars.put("tableName", escapeJava(table.tableName()));
        vars.put("tableComment", doc(table.comment()));
        vars.put("tableCommentLiteral", escapeJava(table.comment()));
        vars.put("entityName", entity);
        vars.put("domainPackage", domainPackage(req, entity));
        vars.put("repositoryPackage", repositoryPackage(req));
        vars.put("eventPackage", eventPackage(req));
        vars.put("applicationServicePackage", applicationServicePackage(req));
        vars.put("portPackage", applicationPortPackage(req));
        vars.put("entityVar", lowerFirst(entity));
        vars.put("restPath", req.namingStrategy().entityToRestPath(entity));
        vars.put("serviceName", req.serviceName());
        vars.put("pkType", pk.javaType());
        vars.put("pkField", pk.fieldName());
        return vars;
    }

    /**
     * 待生成文件：目标路径、可被自定义模板覆盖的模板名，以及延迟执行的内置渲染器。
     */
    private record PlannedFile(String relativePath, String templateName, Supplier<String> builtInRenderer) {
    }
}
