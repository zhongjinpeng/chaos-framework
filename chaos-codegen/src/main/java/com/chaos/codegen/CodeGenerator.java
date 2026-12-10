package com.chaos.codegen;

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
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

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

    private static final int MAX_PAGE_QUERY_FILTERS = 6;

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
                output.add(processFile(request, manifest, file.relativePath(), render(request, file, vars)));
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
    private static void requireJavaIdentifiers(TableModel table) {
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

    private static String aggregatePackageSegment(String entity) {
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
                    pkgPath + "/infrastructure/persistence/repository/" + entity + "QueryRepositoryImpl.java",
                    "ddd/QueryRepositoryImpl.java.tpl",
                    () -> renderDddQueryRepositoryImpl(req, table)));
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
            files.add(new PlannedFile(pkgPath + "/application/port/" + entity + "QueryRepository.java", "ddd/QueryRepository.java.tpl",
                    () -> renderDddQueryRepository(req, table)));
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
    private static String renderApiDto(GenerationRequest req, TableModel table) {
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
    private static String renderApiClient(GenerationRequest req, TableModel table) {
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
     * <p>来自 DDL/JDBC 的注释与表名不可信：{@code tableComment} 已按 Javadoc 上下文转义，
     * {@code tableCommentLiteral} 与 {@code tableName} 已按 Java 字符串字面量转义，模板应在对应上下文中使用。</p>
     */
    private static String render(GenerationRequest req, PlannedFile planned, Map<String, String> vars) {
        if (req.customTemplateDir() != null) {
            Path candidate = req.customTemplateDir().resolve(planned.templateName());
            if (Files.isRegularFile(candidate)) {
                try {
                    String tpl = Files.readString(candidate, StandardCharsets.UTF_8);
                    for (Map.Entry<String, String> entry : vars.entrySet()) {
                        tpl = tpl.replace("{{" + entry.getKey() + "}}", entry.getValue());
                    }
                    return tpl;
                } catch (IOException ex) {
                    throw new IllegalStateException("Failed to read custom template " + candidate, ex);
                }
            }
        }
        return planned.builtInRenderer().get();
    }

    private static Map<String, String> templateVariables(GenerationRequest req, TableModel table) {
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

    private static String renderDddAggregate(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        Set<String> imports = collectImports(bizCols);
        imports.add("com.chaos.domain.model.AggregateRoot");
        imports.add("com.chaos.domain.model.DomainEvent");
        imports.add(eventPackage(req) + "." + entity + "CreatedEvent");
        imports.add("java.util.Objects");

        StringBuilder sb = new StringBuilder();
        sb.append("package ").append(domainPackage(req, entity)).append(";\n\n");
        appendImportsWithPreserveRegion(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("领域聚合根。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n");
        sb.append("public class ").append(entity).append(" extends AggregateRoot<")
                .append(pk.javaType()).append("> {\n\n");
        sb.append("    private ").append(pk.javaType()).append(' ').append(pk.fieldName()).append(";\n");
        for (ColumnModel col : bizCols) {
            sb.append("    private ").append(col.javaType()).append(' ').append(col.fieldName()).append(";\n");
        }
        sb.append("\n    private ").append(entity).append("(")
                .append(pk.javaType()).append(' ').append(pk.fieldName());
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.javaType()).append(' ').append(col.fieldName());
        }
        sb.append(") {\n        this.").append(pk.fieldName()).append(" = ").append(pk.fieldName()).append(";\n");
        appendFieldAssignments(sb, bizCols);
        sb.append("    }\n\n    public static ").append(entity).append(" create(");
        appendParamList(sb, bizCols);
        sb.append(") {\n        ").append(entity).append(" aggregate = new ").append(entity).append("(null");
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.fieldName());
        }
        sb.append(");\n        aggregate.registerEvent(").append(entity).append("CreatedEvent.of(\"\"");
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.fieldName());
        }
        sb.append("));\n        return aggregate;\n    }\n\n    public static ").append(entity).append(" restore(")
                .append(pk.javaType()).append(' ').append(pk.fieldName());
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.javaType()).append(' ').append(col.fieldName());
        }
        sb.append(") {\n        return new ").append(entity).append("(").append(pk.fieldName());
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.fieldName());
        }
        sb.append(");\n    }\n\n    public void update(");
        appendParamList(sb, bizCols);
        sb.append(") {\n");
        appendFieldAssignments(sb, bizCols);
        sb.append("    }\n\n    public void markPersisted(").append(pk.javaType()).append(' ').append(pk.fieldName())
                .append(") {\n        this.").append(pk.fieldName()).append(" = Objects.requireNonNull(")
                .append(pk.fieldName()).append(", \"id must not be null\");\n")
                .append("        for (DomainEvent event : pullDomainEvents()) {\n")
                .append("            if (event instanceof ").append(entity)
                .append("CreatedEvent createdEvent && createdEvent.aggregateId().isEmpty()) {\n")
                .append("                registerEvent(createdEvent.withAggregateId(String.valueOf(")
                .append(pk.fieldName()).append(")));\n")
                .append("            } else {\n")
                .append("                registerEvent(event);\n")
                .append("            }\n")
                .append("        }\n")
                .append("    }\n\n");
        sb.append("    @Override\n    public ").append(pk.javaType()).append(" id() {\n        return ")
                .append(pk.fieldName()).append(";\n    }\n");
        for (ColumnModel col : bizCols) {
            sb.append("\n    public ").append(col.javaType()).append(' ').append(col.fieldName())
                    .append("() {\n        return ").append(col.fieldName()).append(";\n    }\n");
        }
        sb.append("\n    // @chaos-preserve-start:domain-methods\n")
                .append("    // @chaos-preserve-end:domain-methods\n}\n");
        return sb.toString();
    }

    private static void appendFieldAssignments(StringBuilder sb, List<ColumnModel> bizCols) {
        for (ColumnModel col : bizCols) {
            sb.append("        this.").append(col.fieldName()).append(" = ");
            if (!col.nullable()) {
                sb.append("Objects.requireNonNull(").append(col.fieldName())
                        .append(", \"").append(col.fieldName()).append(" must not be null\");\n");
            } else {
                sb.append(col.fieldName()).append(";\n");
            }
        }
    }

    private static String renderDddCreatedEvent(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        List<ColumnModel> bizCols = editableColumns(table);
        Set<String> imports = collectImports(bizCols);
        imports.add("com.chaos.domain.model.DomainEvent");
        imports.add("java.time.Instant");
        imports.add("java.util.UUID");

        StringBuilder sb = new StringBuilder("package ").append(eventPackage(req)).append(";\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("已创建领域事件。\n *\n")
                .append(" * @param eventId 事件唯一标识\n")
                .append(" * @param aggregateId 聚合根标识\n");
        for (ColumnModel col : bizCols) {
            sb.append(" * @param ").append(col.fieldName()).append(' ').append(doc(col.comment())).append('\n');
        }
        sb.append(" * @param occurredAt 事件发生时间\n")
                .append(" * @author ").append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("public record ").append(entity).append("CreatedEvent(\n")
                .append("        String eventId,\n")
                .append("        String aggregateId,\n");
        for (ColumnModel col : bizCols) {
            sb.append("        ").append(col.javaType()).append(' ').append(col.fieldName()).append(",\n");
        }
        sb.append("        Instant occurredAt\n) implements DomainEvent {\n\n")
                .append("    public static ").append(entity).append("CreatedEvent of(String aggregateId");
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.javaType()).append(' ').append(col.fieldName());
        }
        sb.append(") {\n        return new ").append(entity)
                .append("CreatedEvent(UUID.randomUUID().toString(), aggregateId == null ? \"\" : aggregateId");
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.fieldName());
        }
        sb.append(", Instant.now());\n    }\n\n")
                .append("    public ").append(entity).append("CreatedEvent withAggregateId(String newAggregateId) {\n")
                .append("        return new ").append(entity).append("CreatedEvent(eventId, newAggregateId");
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(col.fieldName());
        }
        sb.append(", occurredAt);\n    }\n}\n");
        return sb.toString();
    }

    private static String renderDddRepository(GenerationRequest req, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        String entity = table.entityName();
        return "package " + repositoryPackage(req) + ";\n\n"
                + "import " + domainPackage(req, entity) + "." + entity + ";\n"
                + "import com.chaos.domain.repository.Repository;\n"
                + "// @chaos-preserve-start:custom-imports\n"
                + "// @chaos-preserve-end:custom-imports\n\n"
                + "/**\n * " + doc(table.comment()) + "聚合写仓储端口。\n *\n"
                + " * <p>只按聚合整体读写（{@code findById}/{@code save}/{@code remove}），不承载分页和读视图；\n"
                + " * 列表与详情查询走应用层读端口 {@code " + entity + "QueryRepository}。</p>\n *\n"
                + " * @author " + req.author() + "\n * @since 1.0.0\n */\n"
                + "public interface " + entity + "Repository extends Repository<" + entity + ", " + pk.javaType() + "> {\n\n"
                + "    // @chaos-preserve-start:repository-methods\n"
                + "    // @chaos-preserve-end:repository-methods\n"
                + "}\n";
    }

    private static String renderPersistenceObject(String pkg, String className, String author, TableModel table) {
        Set<String> imports = collectImports(table.columns());
        imports.add("com.baomidou.mybatisplus.annotation.IdType");
        imports.add("com.baomidou.mybatisplus.annotation.TableId");
        imports.add("com.baomidou.mybatisplus.annotation.TableName");
        boolean hasEncryptedColumn = table.columns().stream().anyMatch(ColumnModel::encrypted);
        for (ColumnModel col : table.columns()) {
            if (col.primaryKey()) {
                continue;
            }
            String colName = col.columnName().toLowerCase(Locale.ROOT);
            if ("version".equals(colName)) {
                imports.add("com.baomidou.mybatisplus.annotation.Version");
            } else if ("created_at".equals(colName) || "created_by".equals(colName)
                    || "updated_at".equals(colName) || "updated_by".equals(colName)) {
                imports.add("com.baomidou.mybatisplus.annotation.FieldFill");
                imports.add("com.baomidou.mybatisplus.annotation.TableField");
            } else if ("deleted".equals(colName)) {
                imports.add("com.baomidou.mybatisplus.annotation.TableLogic");
            }
            if (col.encrypted()) {
                imports.add("com.baomidou.mybatisplus.annotation.TableField");
                imports.add("com.chaos.mybatis.crypto.EncryptedStringTypeHandler");
            }
            if (col.blindIndexSource().isPresent()) {
                imports.add("com.chaos.mybatis.crypto.BlindIndex");
            }
        }
        String tableAnnotation = hasEncryptedColumn
                ? "@TableName(value = \"" + escapeJava(table.tableName()) + "\", autoResultMap = true)"
                : "@TableName(\"" + escapeJava(table.tableName()) + "\")";
        StringBuilder sb = new StringBuilder("package ").append(pkg).append(";\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("数据库持久化对象（对应表 {@code ")
                .append(doc(table.tableName())).append("}）。\n *\n * @author ").append(author)
                .append("\n * @since 1.0.0\n */\n").append(tableAnnotation).append('\n')
                .append("public class ").append(className).append(" {\n\n");
        for (ColumnModel col : table.columns()) {
            String colName = col.columnName().toLowerCase(Locale.ROOT);
            if (col.primaryKey()) {
                sb.append("    @TableId(type = IdType.ASSIGN_ID)\n");
            } else if ("version".equals(colName)) {
                sb.append("    @Version\n");
            } else if ("created_at".equals(colName) || "created_by".equals(colName)) {
                sb.append("    @TableField(fill = FieldFill.INSERT)\n");
            } else if ("updated_at".equals(colName) || "updated_by".equals(colName)) {
                sb.append("    @TableField(fill = FieldFill.INSERT_UPDATE)\n");
            } else if ("deleted".equals(colName)) {
                sb.append("    @TableLogic\n");
            } else if (col.encrypted()) {
                sb.append("    /**\n     * 加密存储，默认写 v1 密文。需要把密文绑定到 {@code ")
                        .append(doc(table.tableName())).append('.').append(doc(col.columnName()))
                        .append("}（v2 格式，解密时校验表名与列名，密文挪到其他列无法解密）时，\n")
                        .append("     * 新建 {@code EncryptedStringTypeHandler} 子类并在无参构造中调用 {@code super(\"")
                        .append(doc(table.tableName())).append("\", \"").append(doc(col.columnName()))
                        .append("\")}，\n     * 再替换此处与 Mapper XML 中的 typeHandler。低于 3.0.0 的实例无法读取 v2 密文。\n")
                        .append("     */\n");
                sb.append("    @TableField(typeHandler = EncryptedStringTypeHandler.class)\n");
            }
            if (col.blindIndexSource().isPresent()) {
                sb.append("    @BlindIndex(sourceField = \"").append(escapeJava(col.blindIndexSource().get())).append("\")\n");
            }
            sb.append("    private ").append(col.javaType()).append(' ').append(col.fieldName()).append(";\n\n");
        }
        for (ColumnModel col : table.columns()) {
            String cap = upperFirst(col.fieldName());
            sb.append("    public ").append(col.javaType()).append(" get").append(cap).append("() {\n")
                    .append("        return ").append(col.fieldName()).append(";\n    }\n\n")
                    .append("    public void set").append(cap).append("(").append(col.javaType())
                    .append(' ').append(col.fieldName()).append(") {\n        this.")
                    .append(col.fieldName()).append(" = ").append(col.fieldName()).append(";\n    }\n\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String renderMybatisMapper(
            String pkg, String poFqcn, String poSimpleName, String entity, String author) {
        return "package " + pkg + ";\n\n"
                + "import com.baomidou.mybatisplus.core.mapper.BaseMapper;\n"
                + "import " + poFqcn + ";\n"
                + "import org.apache.ibatis.annotations.Mapper;\n\n"
                + "/**\n * " + entity + " MyBatis-Plus Mapper 接口。\n *\n * @author " + author + "\n * @since 1.0.0\n */\n"
                + "@Mapper\n"
                + "public interface " + entity + "Mapper extends BaseMapper<" + poSimpleName + "> {\n"
                + "}\n";
    }

    private static String renderMybatisMapperXml(String mapperFqcn, String poFqcn, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" \"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n")
                .append("<mapper namespace=\"").append(mapperFqcn).append("\">\n\n")
                .append("    <resultMap id=\"BaseResultMap\" type=\"").append(poFqcn).append("\">\n")
                .append("        <id column=\"").append(escapeXml(pk.columnName()))
                .append("\" property=\"").append(pk.fieldName()).append("\"/>\n");
        for (ColumnModel col : table.columns()) {
            if (!col.primaryKey()) {
                sb.append("        <result column=\"").append(escapeXml(col.columnName()))
                        .append("\" property=\"").append(col.fieldName()).append("\"");
                if (col.encrypted()) {
                    sb.append(" typeHandler=\"com.chaos.mybatis.crypto.EncryptedStringTypeHandler\"");
                }
                sb.append("/>\n");
            }
        }
        sb.append("    </resultMap>\n\n")
                .append("    <sql id=\"Base_Column_List\">\n        ");
        for (int i = 0; i < table.columns().size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(escapeXml(table.columns().get(i).columnName()));
        }
        sb.append("\n    </sql>\n\n")
                .append("    <!-- @chaos-preserve-start:custom-sql -->\n")
                .append("    <!-- @chaos-preserve-end:custom-sql -->\n")
                .append("</mapper>\n");
        return sb.toString();
    }

    private static Optional<ColumnModel> longVersionColumn(TableModel table) {
        return table.columns().stream()
                .filter(c -> "version".equalsIgnoreCase(c.columnName()) && "Long".equals(c.javaType()))
                .findFirst();
    }

    private static String renderDddConverter(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        Optional<ColumnModel> versionCol = longVersionColumn(table);
        // 变量名与类型名一致（开发规范 4）
        String poVar = lowerFirst(entity) + "PO";
        StringBuilder sb = new StringBuilder("package ")
                .append(req.basePackage()).append(".infrastructure.persistence.converter;\n\n")
                .append("import ").append(req.basePackage()).append(".application.result.").append(entity).append("Result;\n")
                .append("import ").append(domainPackage(req, entity)).append(".").append(entity).append(";\n")
                .append("import ").append(req.basePackage()).append(".infrastructure.persistence.po.").append(entity).append("PO;\n\n")
                .append("/**\n * ").append(doc(table.comment())).append("领域模型与持久化对象转换器。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("public final class ").append(entity).append("Converter {\n\n")
                .append("    private ").append(entity).append("Converter() {\n    }\n\n")
                .append("    public static ").append(entity).append("PO toPO(").append(entity).append(" domain) {\n")
                .append("        ").append(entity).append("PO ").append(poVar).append(" = new ").append(entity).append("PO();\n")
                .append("        ").append(poVar).append(".set").append(upperFirst(pk.fieldName())).append("(domain.id());\n");
        for (ColumnModel col : bizCols) {
            sb.append("        ").append(poVar).append(".set").append(upperFirst(col.fieldName()))
                    .append("(domain.").append(col.fieldName()).append("());\n");
        }
        versionCol.ifPresent(col -> sb.append("        ").append(poVar).append(".set")
                .append(upperFirst(col.fieldName())).append("(domain.version());\n"));
        sb.append("        return ").append(poVar).append(";\n    }\n\n    public static ").append(entity)
                .append(" toDomain(").append(entity).append("PO ").append(poVar).append(") {\n        ")
                .append(entity).append(" domain = ")
                .append(entity).append(".restore(").append(poVar).append(".get").append(upperFirst(pk.fieldName())).append("()");
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(poVar).append(".get").append(upperFirst(col.fieldName())).append("()");
        }
        sb.append(");\n");
        versionCol.ifPresent(col -> sb.append("        domain.assignVersion(").append(poVar).append(".get")
                .append(upperFirst(col.fieldName())).append("());\n"));
        sb.append("        return domain;\n    }\n\n    public static ").append(entity).append("Result toResult(")
                .append(entity).append("PO ").append(poVar).append(") {\n        return new ").append(entity)
                .append("Result(").append(poVar).append(".get").append(upperFirst(pk.fieldName())).append("()");
        for (ColumnModel col : bizCols) {
            sb.append(", ").append(poVar).append(".get").append(upperFirst(col.fieldName())).append("()");
        }
        sb.append(");\n    }\n}\n");
        return sb.toString();
    }

    private static String renderDddRepositoryImpl(GenerationRequest req, TableModel table) {
        // 字段与变量名与类型名一致（开发规范 4）
        String mapperVar = lowerFirst(table.entityName()) + "Mapper";
        String poVar = lowerFirst(table.entityName()) + "PO";
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        String pkGetter = "get" + upperFirst(pk.fieldName());
        Optional<ColumnModel> versionCol = longVersionColumn(table);
        Set<String> imports = new TreeSet<>();
        if (table.hasVersionColumn()) {
            imports.add("com.chaos.core.exception.BizException");
            imports.add("com.chaos.core.exception.CommonErrorCode");
        }
        imports.add(domainPackage(req, entity) + "." + entity);
        imports.add(repositoryPackage(req) + "." + entity + "Repository");
        imports.add(req.basePackage() + ".infrastructure.persistence.converter." + entity + "Converter");
        imports.add(req.basePackage() + ".infrastructure.persistence.mapper." + entity + "Mapper");
        imports.add(req.basePackage() + ".infrastructure.persistence.po." + entity + "PO");
        imports.add("java.util.Optional");
        imports.add("org.springframework.stereotype.Repository");

        StringBuilder sb = new StringBuilder("package ")
                .append(req.basePackage()).append(".infrastructure.persistence.repository;\n\n");
        appendImportsWithPreserveRegion(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("聚合写仓储 MyBatis-Plus 适配器实现。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("@Repository\n")
                .append("public class ").append(entity).append("RepositoryImpl implements ").append(entity).append("Repository {\n\n")
                .append("    private final ").append(entity).append("Mapper ").append(mapperVar).append(";\n\n")
                .append("    public ").append(entity).append("RepositoryImpl(").append(entity).append("Mapper ").append(mapperVar).append(") {\n")
                .append("        this.").append(mapperVar).append(" = ").append(mapperVar).append(";\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public Optional<").append(entity).append("> findById(").append(pk.javaType()).append(" id) {\n")
                .append("        ").append(entity).append("PO ").append(poVar).append(" = ").append(mapperVar).append(".selectById(id);\n")
                .append("        return ").append(poVar).append(" == null ? Optional.empty() : Optional.of(")
                .append(entity).append("Converter.toDomain(").append(poVar).append("));\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public void save(").append(entity).append(" aggregate) {\n")
                .append("        ").append(entity).append("PO ").append(poVar).append(" = ").append(entity).append("Converter.toPO(aggregate);\n")
                .append("        if (aggregate.id() == null) {\n")
                .append("            ").append(mapperVar).append(".insert(").append(poVar).append(");\n")
                .append("            aggregate.markPersisted(").append(poVar).append('.').append(pkGetter).append("());\n");
        versionCol.ifPresent(col -> sb.append("            aggregate.assignVersion(").append(poVar)
                .append(".get").append(upperFirst(col.fieldName())).append("());\n"));
        sb.append("        } else {\n");
        if (table.hasVersionColumn()) {
            sb.append("            int updated = ").append(mapperVar).append(".updateById(").append(poVar).append(");\n")
                    .append("            if (updated == 0) {\n")
                    .append("                throw new BizException(CommonErrorCode.CONFLICT);\n")
                    .append("            }\n");
            versionCol.ifPresent(col -> sb.append("            aggregate.assignVersion(").append(poVar)
                    .append(".get").append(upperFirst(col.fieldName())).append("());\n"));
        } else {
            sb.append("            ").append(mapperVar).append(".updateById(").append(poVar).append(");\n");
        }
        sb.append("        }\n    }\n\n")
                .append("    @Override\n")
                .append("    public void remove(").append(entity).append(" aggregate) {\n")
                .append("        if (aggregate != null && aggregate.id() != null) {\n")
                .append("            ").append(mapperVar).append(".deleteById(aggregate.id());\n")
                .append("        }\n")
                .append("    }\n\n")
                .append("    // @chaos-preserve-start:repository-methods\n")
                .append("    // @chaos-preserve-end:repository-methods\n")
                .append("}\n");
        return sb.toString();
    }

    /**
     * 渲染应用层读端口：分页与详情直接返回 {@code Result} 读模型，不经过聚合重建，实现位于基础设施层。
     */
    private static String renderDddQueryRepository(GenerationRequest req, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        String entity = table.entityName();
        Set<String> imports = new TreeSet<>();
        if (!pk.javaImport().isEmpty()) {
            imports.add(pk.javaImport());
        }
        imports.add("com.chaos.core.result.PageResult");
        imports.add(req.basePackage() + ".application.query." + entity + "PageQuery");
        imports.add(req.basePackage() + ".application.result." + entity + "Result");
        imports.add("java.util.Optional");
        StringBuilder sb = new StringBuilder("package ").append(applicationPortPackage(req)).append(";\n\n");
        appendImportsWithPreserveRegion(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("读侧查询端口。\n *\n")
                .append(" * <p>列表、详情等读视图直接投影为 {@code ").append(entity)
                .append("Result}，不重建聚合；写操作走领域层 {@code ").append(entity).append("Repository}。</p>\n *\n")
                .append(" * @author ").append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("public interface ").append(entity).append("QueryRepository {\n\n")
                .append("    /**\n     * 按主键查询").append(doc(table.comment())).append("读模型。\n     *\n")
                .append("     * @param id 主键\n     * @return 读模型，不存在时为空\n     */\n")
                .append("    Optional<").append(entity).append("Result> findResultById(").append(pk.javaType()).append(" id);\n\n")
                .append("    /**\n     * 按条件分页查询").append(doc(table.comment())).append("读模型。\n     *\n")
                .append("     * @param query 分页与筛选条件\n     * @return 分页结果\n     */\n")
                .append("    PageResult<").append(entity).append("Result> page(").append(entity).append("PageQuery query);\n\n")
                .append("    // @chaos-preserve-start:query-methods\n")
                .append("    // @chaos-preserve-end:query-methods\n")
                .append("}\n");
        return sb.toString();
    }

    /**
     * 渲染读端口的 MyBatis-Plus 实现：通过 Mapper 查询 PO，由 Converter 直接投影为 {@code Result}。
     */
    private static String renderDddQueryRepositoryImpl(GenerationRequest req, TableModel table) {
        // 字段与变量名与类型名一致（开发规范 4）
        String entity = table.entityName();
        String mapperVar = lowerFirst(entity) + "Mapper";
        String poVar = lowerFirst(entity) + "PO";
        ColumnModel pk = table.primaryKeyColumn();
        Set<String> imports = new TreeSet<>();
        if (!pk.javaImport().isEmpty()) {
            imports.add(pk.javaImport());
        }
        imports.add("com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper");
        imports.add("com.baomidou.mybatisplus.extension.plugins.pagination.Page");
        imports.add("com.chaos.core.result.PageQuery");
        imports.add("com.chaos.core.result.PageResult");
        imports.add(applicationPortPackage(req) + "." + entity + "QueryRepository");
        imports.add(req.basePackage() + ".application.query." + entity + "PageQuery");
        imports.add(req.basePackage() + ".application.result." + entity + "Result");
        imports.add(req.basePackage() + ".infrastructure.persistence.converter." + entity + "Converter");
        imports.add(req.basePackage() + ".infrastructure.persistence.mapper." + entity + "Mapper");
        imports.add(req.basePackage() + ".infrastructure.persistence.po." + entity + "PO");
        imports.add("com.chaos.mybatis.support.PageResults");
        imports.add("java.util.Optional");
        imports.add("org.springframework.stereotype.Repository");

        StringBuilder sb = new StringBuilder("package ")
                .append(req.basePackage()).append(".infrastructure.persistence.repository;\n\n");
        appendImportsWithPreserveRegion(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("读侧查询 MyBatis-Plus 适配器实现。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("@Repository\n")
                .append("public class ").append(entity).append("QueryRepositoryImpl implements ")
                .append(entity).append("QueryRepository {\n\n")
                .append("    private final ").append(entity).append("Mapper ").append(mapperVar).append(";\n\n")
                .append("    public ").append(entity).append("QueryRepositoryImpl(").append(entity).append("Mapper ")
                .append(mapperVar).append(") {\n")
                .append("        this.").append(mapperVar).append(" = ").append(mapperVar).append(";\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public Optional<").append(entity).append("Result> findResultById(").append(pk.javaType()).append(" id) {\n")
                .append("        ").append(entity).append("PO ").append(poVar).append(" = ").append(mapperVar).append(".selectById(id);\n")
                .append("        return Optional.ofNullable(").append(poVar).append(").map(").append(entity).append("Converter::toResult);\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public PageResult<").append(entity).append("Result> page(").append(entity).append("PageQuery query) {\n")
                .append("        PageQuery pageQuery = query.toPageQuery();\n")
                .append(pageFilterWrapper(entity + "PO", table))
                .append("        Page<").append(entity).append("PO> resultPage = ").append(mapperVar).append(".selectPage(\n")
                .append("                Page.of(pageQuery.pageNo(), pageQuery.pageSize()),\n")
                .append("                wrapper);\n")
                .append("        return PageResults.from(resultPage, ").append(entity).append("Converter::toResult);\n")
                .append("    }\n\n")
                .append("    // @chaos-preserve-start:query-methods\n")
                .append("    // @chaos-preserve-end:query-methods\n")
                .append("}\n");
        return sb.toString();
    }

    /**
     * 生成分页查询条件：可筛选的字符串列中名称、标题、备注类模糊匹配，其余列等值匹配，按主键倒序。
     */
    private static String pageFilterWrapper(String rowType, TableModel table) {
        String pkGetter = "get" + upperFirst(table.primaryKeyColumn().fieldName());
        StringBuilder block = new StringBuilder();
        block.append("        LambdaQueryWrapper<").append(rowType).append("> wrapper = new LambdaQueryWrapper<>();\n");
        for (ColumnModel col : filterableColumns(table)) {
            String f = col.fieldName();
            String getter = rowType + "::get" + upperFirst(f);
            if ("String".equals(col.javaType())) {
                String lowerField = f.toLowerCase(Locale.ROOT);
                boolean fuzzy = lowerField.endsWith("name")
                        || lowerField.endsWith("title")
                        || lowerField.endsWith("remark")
                        || lowerField.endsWith("note");
                String method = fuzzy ? "like" : "eq";
                block.append("        wrapper.").append(method)
                        .append("(query.").append(f).append("() != null && !query.").append(f).append("().isBlank(), ")
                        .append(getter).append(", query.").append(f).append("());\n");
            } else {
                block.append("        wrapper.eq(query.").append(f).append("() != null, ")
                        .append(getter).append(", query.").append(f).append("());\n");
            }
        }
        block.append("        wrapper.orderByDesc(").append(rowType).append("::").append(pkGetter).append(");\n");
        return block.toString();
    }

    private static String renderDddCreateCommand(GenerationRequest req, TableModel table) {
        List<ColumnModel> bizCols = editableColumns(table);
        Set<String> imports = collectImports(bizCols);
        StringBuilder sb = new StringBuilder("package ").append(req.basePackage()).append(".application.command;\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * 创建").append(doc(table.comment())).append("应用层命令。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("public record Create").append(table.entityName()).append("Command(");
        appendParamList(sb, bizCols);
        sb.append(") {\n}\n");
        return sb.toString();
    }

    private static String renderDddUpdateCommand(GenerationRequest req, TableModel table) {
        List<ColumnModel> allCols = new ArrayList<>();
        allCols.add(table.primaryKeyColumn());
        allCols.addAll(editableColumns(table));
        Set<String> imports = collectImports(allCols);
        StringBuilder sb = new StringBuilder("package ").append(req.basePackage()).append(".application.command;\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * 更新").append(doc(table.comment())).append("应用层命令。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("public record Update").append(table.entityName()).append("Command(");
        appendParamList(sb, allCols);
        sb.append(") {\n}\n");
        return sb.toString();
    }

    private static String renderPageQuery(String pkg, String author, TableModel table) {
        List<ColumnModel> filterCols = filterableColumns(table);
        Set<String> imports = collectImports(filterCols);
        imports.add("com.chaos.core.result.PageQuery");
        StringBuilder sb = new StringBuilder("package ").append(pkg).append(";\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("分页查询对象。\n *\n")
                .append(" * @param current 当前页码（从 1 开始）\n")
                .append(" * @param size 每页条数\n");
        for (ColumnModel col : filterCols) {
            sb.append(" * @param ").append(col.fieldName()).append(' ').append(doc(col.comment())).append("（可选筛选条件）\n");
        }
        sb.append(" * @author ").append(author).append("\n * @since 1.0.0\n */\n");
        if (filterCols.isEmpty()) {
            sb.append("public record ").append(table.entityName()).append("PageQuery(long current, long size) {\n\n")
                    .append("    public PageQuery toPageQuery() {\n")
                    .append("        return new PageQuery(current, size);\n")
                    .append("    }\n}\n");
            return sb.toString();
        }
        sb.append("public record ").append(table.entityName()).append("PageQuery(\n")
                .append("        long current,\n")
                .append("        long size");
        for (ColumnModel col : filterCols) {
            sb.append(",\n        ").append(col.javaType()).append(' ').append(col.fieldName());
        }
        sb.append("\n) {\n\n")
                .append("    public ").append(table.entityName()).append("PageQuery(long current, long size) {\n")
                .append("        this(current, size");
        for (int i = 0; i < filterCols.size(); i++) {
            sb.append(", null");
        }
        sb.append(");\n    }\n\n")
                .append("    public PageQuery toPageQuery() {\n")
                .append("        return new PageQuery(current, size);\n")
                .append("    }\n}\n");
        return sb.toString();
    }

    private static String renderDddResult(GenerationRequest req, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        List<ColumnModel> all = new ArrayList<>();
        all.add(pk);
        all.addAll(bizCols);
        Set<String> imports = collectImports(all);
        imports.add(domainPackage(req, table.entityName()) + "." + table.entityName());
        StringBuilder sb = new StringBuilder("package ").append(req.basePackage()).append(".application.result;\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("应用层读结果。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("public record ").append(table.entityName()).append("Result(");
        appendParamList(sb, all);
        sb.append(") {\n\n    public static ").append(table.entityName()).append("Result from(")
                .append(table.entityName()).append(" domain) {\n        return new ")
                .append(table.entityName()).append("Result(domain.id()");
        for (ColumnModel col : bizCols) {
            sb.append(", domain.").append(col.fieldName()).append("()");
        }
        sb.append(");\n    }\n}\n");
        return sb.toString();
    }

    private static String renderDddResponse(GenerationRequest req, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        List<ColumnModel> all = new ArrayList<>();
        all.add(pk);
        all.addAll(bizCols);
        Set<String> imports = collectImports(all);
        imports.add("io.swagger.v3.oas.annotations.media.Schema");
        imports.add(req.basePackage() + ".application.result." + table.entityName() + "Result");
        collectViewAnnotationImports(all, imports);
        StringBuilder sb = new StringBuilder("package ")
                .append(req.basePackage()).append(".interfaces.rest.response;\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("接口响应视图。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("@Schema(description = \"").append(escapeJava(table.comment())).append("响应视图\")\n")
                .append("public record ").append(table.entityName()).append("Response(\n");
        for (int i = 0; i < all.size(); i++) {
            ColumnModel col = all.get(i);
            sb.append("        @Schema(description = \"").append(escapeJava(col.comment())).append("\") ");
            appendViewComponentAnnotations(sb, col);
            sb.append(col.javaType()).append(' ').append(col.fieldName())
                    .append(i + 1 < all.size() ? ",\n" : "\n");
        }
        sb.append(") {\n\n    public static ").append(table.entityName()).append("Response from(")
                .append(table.entityName()).append("Result result) {\n        return new ")
                .append(table.entityName()).append("Response(");
        for (int i = 0; i < all.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("result.").append(all.get(i).fieldName()).append("()");
        }
        sb.append(");\n    }\n}\n");
        return sb.toString();
    }

    private static void collectViewAnnotationImports(List<ColumnModel> columns, Set<String> imports) {
        for (ColumnModel col : columns) {
            if (col.dictType().isPresent()) {
                imports.add("com.chaos.core.dict.Dict");
            }
            if (col.sensitiveStrategy().isPresent()) {
                imports.add("com.chaos.core.sensitive.Sensitive");
                imports.add("com.chaos.core.sensitive.SensitiveStrategy");
            }
        }
    }

    private static void appendViewComponentAnnotations(StringBuilder sb, ColumnModel col) {
        col.dictType().ifPresent(dict -> sb.append("@Dict(\"").append(escapeJava(dict)).append("\") "));
        col.sensitiveStrategy().ifPresent(strategy -> sb.append("@Sensitive(SensitiveStrategy.").append(strategy).append(") "));
    }

    private static String renderValidatedRequestRecord(
            String pkg, String recordName, String description, String author, TableModel table, boolean includePrimaryKey) {
        List<ColumnModel> cols = new ArrayList<>();
        if (includePrimaryKey) {
            cols.add(table.primaryKeyColumn());
        }
        cols.addAll(editableColumns(table));
        Set<String> imports = collectImports(cols);
        imports.add("io.swagger.v3.oas.annotations.media.Schema");
        for (ColumnModel col : cols) {
            boolean required = col.primaryKey() || !col.nullable();
            if (required) {
                imports.add("String".equals(col.javaType())
                        ? "jakarta.validation.constraints.NotBlank"
                        : "jakarta.validation.constraints.NotNull");
            }
            if ("String".equals(col.javaType()) && col.maxLength() > 0) {
                imports.add("jakarta.validation.constraints.Size");
            }
        }
        StringBuilder sb = new StringBuilder("package ").append(pkg).append(";\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * ").append(doc(description)).append("。\n *\n * @author ")
                .append(author).append("\n * @since 1.0.0\n */\n")
                .append("@Schema(description = \"").append(escapeJava(description)).append("\")\n")
                .append("public record ").append(recordName).append("(\n");
        for (int i = 0; i < cols.size(); i++) {
            ColumnModel col = cols.get(i);
            sb.append("        @Schema(description = \"").append(escapeJava(col.comment())).append("\")\n");
            boolean required = col.primaryKey() || !col.nullable();
            if (required) {
                if ("String".equals(col.javaType())) {
                    sb.append("        @NotBlank(message = \"").append(escapeJava(col.comment())).append("不能为空\")\n");
                } else {
                    sb.append("        @NotNull(message = \"").append(escapeJava(col.comment())).append("不能为空\")\n");
                }
            }
            if ("String".equals(col.javaType()) && col.maxLength() > 0) {
                sb.append("        @Size(max = ").append(col.maxLength()).append(", message = \"")
                        .append(escapeJava(col.comment())).append("长度不能超过 ").append(col.maxLength()).append("\")\n");
            }
            sb.append("        ").append(col.javaType()).append(' ').append(col.fieldName())
                    .append(i + 1 < cols.size() ? ",\n" : "\n");
        }
        sb.append(") {\n}\n");
        return sb.toString();
    }

    private static String renderDddApplicationService(GenerationRequest req, TableModel table) {
        // 字段名与类型名一致（开发规范 4）
        String repositoryVar = lowerFirst(table.entityName()) + "Repository";
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        StringBuilder bizArgs = new StringBuilder();
        for (int i = 0; i < bizCols.size(); i++) {
            if (i > 0) {
                bizArgs.append(", ");
            }
            bizArgs.append("command.").append(bizCols.get(i).fieldName()).append("()");
        }
        String queryRepositoryVar = lowerFirst(entity) + "QueryRepository";
        return "package " + applicationServicePackage(req) + ";\n\n"
                + "import com.chaos.audit.operation.OperationLog;\n"
                + "import com.chaos.core.exception.BizException;\n"
                + "import com.chaos.core.exception.CommonErrorCode;\n"
                + "import com.chaos.core.result.PageResult;\n"
                + "import " + req.basePackage() + ".application.command.Create" + entity + "Command;\n"
                + "import " + req.basePackage() + ".application.command.Update" + entity + "Command;\n"
                + "import " + applicationPortPackage(req) + "." + entity + "QueryRepository;\n"
                + "import " + req.basePackage() + ".application.query." + entity + "PageQuery;\n"
                + "import " + req.basePackage() + ".application.result." + entity + "Result;\n"
                + "import " + domainPackage(req, entity) + "." + entity + ";\n"
                + "import " + repositoryPackage(req) + "." + entity + "Repository;\n"
                + "import com.chaos.service.event.DomainEventPublisher;\n"
                + "import com.chaos.service.transaction.TransactionExecutor;\n"
                + "import org.springframework.stereotype.Service;\n"
                + "// @chaos-preserve-start:custom-imports\n"
                + "// @chaos-preserve-end:custom-imports\n\n"
                + "/**\n * " + doc(table.comment()) + "应用服务。\n *\n * @author " + req.author() + "\n * @since 1.0.0\n */\n"
                + "@Service\n"
                + "public class " + entity + "ApplicationService {\n\n"
                + "    private final " + entity + "Repository " + repositoryVar + ";\n"
                + "    private final " + entity + "QueryRepository " + queryRepositoryVar + ";\n"
                + "    private final TransactionExecutor transactionExecutor;\n"
                + "    private final DomainEventPublisher domainEventPublisher;\n\n"
                + "    public " + entity + "ApplicationService(\n"
                + "            " + entity + "Repository " + repositoryVar + ",\n"
                + "            " + entity + "QueryRepository " + queryRepositoryVar + ",\n"
                + "            TransactionExecutor transactionExecutor,\n"
                + "            DomainEventPublisher domainEventPublisher) {\n"
                + "        this." + repositoryVar + " = " + repositoryVar + ";\n"
                + "        this." + queryRepositoryVar + " = " + queryRepositoryVar + ";\n"
                + "        this.transactionExecutor = transactionExecutor;\n"
                + "        this.domainEventPublisher = domainEventPublisher;\n"
                + "    }\n\n"
                + operationLog(table, "create", "新增" + spelText(table.comment()) + " #{#result?." + pk.fieldName() + "()}")
                + "    public " + entity + "Result create(Create" + entity + "Command command) {\n"
                + "        return transactionExecutor.execute(() -> {\n"
                + "            " + entity + " aggregate = " + entity + ".create(" + bizArgs + ");\n"
                + "            " + repositoryVar + ".save(aggregate);\n"
                + "            domainEventPublisher.publishAll(aggregate.pullDomainEvents());\n"
                + "            return " + entity + "Result.from(aggregate);\n"
                + "        });\n"
                + "    }\n\n"
                + operationLog(table, "update", "更新" + spelText(table.comment()) + " #{#command." + pk.fieldName() + "()}")
                + "    public " + entity + "Result update(Update" + entity + "Command command) {\n"
                + "        return transactionExecutor.execute(() -> {\n"
                + "            " + entity + " aggregate = " + repositoryVar + ".findById(command." + pk.fieldName() + "())\n"
                + "                    .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND));\n"
                + "            aggregate.update(" + bizArgs + ");\n"
                + "            " + repositoryVar + ".save(aggregate);\n"
                + "            domainEventPublisher.publishAll(aggregate.pullDomainEvents());\n"
                + "            return " + entity + "Result.from(aggregate);\n"
                + "        });\n"
                + "    }\n\n"
                + operationLog(table, "delete", "删除" + spelText(table.comment()) + " #{#id}")
                + "    public void delete(" + pk.javaType() + " id) {\n"
                + "        transactionExecutor.execute(() -> {\n"
                + "            " + entity + " aggregate = " + repositoryVar + ".findById(id)\n"
                + "                    .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND));\n"
                + "            " + repositoryVar + ".remove(aggregate);\n"
                + "        });\n"
                + "    }\n\n"
                + "    public " + entity + "Result getById(" + pk.javaType() + " id) {\n"
                + "        return " + queryRepositoryVar + ".findResultById(id)\n"
                + "                .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND));\n"
                + "    }\n\n"
                + "    public PageResult<" + entity + "Result> page(" + entity + "PageQuery query) {\n"
                + "        return " + queryRepositoryVar + ".page(query);\n"
                + "    }\n\n"
                + "    // @chaos-preserve-start:app-methods\n"
                + "    // @chaos-preserve-end:app-methods\n"
                + "}\n";
    }

    private static String renderDddController(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        String restPath = req.namingStrategy().entityToRestPath(entity);
        String permPrefix = lowerFirst(entity);
        // 字段名与类型名一致（开发规范 4：OrderService orderService）
        String appService = lowerFirst(entity) + "ApplicationService";
        StringBuilder createArgs = new StringBuilder();
        for (int i = 0; i < bizCols.size(); i++) {
            if (i > 0) {
                createArgs.append(", ");
            }
            createArgs.append("request.").append(bizCols.get(i).fieldName()).append("()");
        }
        String updateArgs = "request." + pk.fieldName() + "()"
                + (createArgs.length() > 0 ? ", " + createArgs : "");
        return "package " + req.basePackage() + ".interfaces.rest;\n\n"
                + "import com.chaos.core.request.IdRequest;\n"
                + "import com.chaos.core.result.PageResult;\n"
                + "import " + applicationServicePackage(req) + "." + entity + "ApplicationService;\n"
                + "import " + req.basePackage() + ".application.command.Create" + entity + "Command;\n"
                + "import " + req.basePackage() + ".application.command.Update" + entity + "Command;\n"
                + "import " + req.basePackage() + ".application.query." + entity + "PageQuery;\n"
                + "import " + req.basePackage() + ".interfaces.rest.request.Create" + entity + "Request;\n"
                + "import " + req.basePackage() + ".interfaces.rest.request.Update" + entity + "Request;\n"
                + "import " + req.basePackage() + ".interfaces.rest.response." + entity + "Response;\n"
                + "import com.chaos.security.annotation.RequireAccess;\n"
                + "import com.chaos.web.idempotent.Idempotent;\n"
                + "import io.swagger.v3.oas.annotations.Operation;\n"
                + "import io.swagger.v3.oas.annotations.tags.Tag;\n"
                + "import jakarta.validation.Valid;\n"
                + "import jakarta.validation.constraints.Max;\n"
                + "import jakarta.validation.constraints.Positive;\n"
                + "import org.springframework.validation.annotation.Validated;\n"
                + "import org.springframework.web.bind.annotation.GetMapping;\n"
                + "import org.springframework.web.bind.annotation.PostMapping;\n"
                + "import org.springframework.web.bind.annotation.RequestBody;\n"
                + "import org.springframework.web.bind.annotation.RequestMapping;\n"
                + "import org.springframework.web.bind.annotation.RequestParam;\n"
                + "import org.springframework.web.bind.annotation.RestController;\n"
                + "// @chaos-preserve-start:custom-imports\n"
                + "// @chaos-preserve-end:custom-imports\n\n"
                + "/**\n * " + doc(table.comment()) + " REST 接口控制器。\n *\n * @author " + req.author() + "\n * @since 1.0.0\n */\n"
                + "@Tag(name = \"" + escapeJava(table.comment()) + "管理\")\n"
                + "@Validated\n"
                + "@RestController\n"
                + "@RequestMapping(\"/api/" + restPath + "\")\n"
                + "public class " + entity + "Controller {\n\n"
                + "    private final " + entity + "ApplicationService " + appService + ";\n\n"
                + "    public " + entity + "Controller(" + entity + "ApplicationService " + appService + ") {\n"
                + "        this." + appService + " = " + appService + ";\n"
                + "    }\n\n"
                + "    @Operation(summary = \"创建" + escapeJava(table.comment()) + "\")\n"
                + "    @PostMapping(\"/create\")\n"
                + "    @Idempotent\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":create\", resourceType = \"" + permPrefix + "\")\n"
                + "    public " + entity + "Response create(@Valid @RequestBody Create" + entity + "Request request) {\n"
                + "        return " + entity + "Response.from(" + appService + ".create(new Create" + entity + "Command(" + createArgs + ")));\n"
                + "    }\n\n"
                + "    @Operation(summary = \"更新" + escapeJava(table.comment()) + "\")\n"
                + "    @PostMapping(\"/update\")\n"
                + "    @Idempotent\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":update\", resourceType = \"" + permPrefix
                + "\", resourceId = \"#request." + pk.fieldName() + "\")\n"
                + "    public " + entity + "Response update(@Valid @RequestBody Update" + entity + "Request request) {\n"
                + "        return " + entity + "Response.from(" + appService + ".update(new Update" + entity + "Command(" + updateArgs + ")));\n"
                + "    }\n\n"
                + "    @Operation(summary = \"删除" + escapeJava(table.comment()) + "\")\n"
                + "    @PostMapping(\"/delete\")\n"
                + "    @Idempotent\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":delete\", resourceType = \"" + permPrefix + "\", resourceId = \"#request.id\")\n"
                + "    public void delete(@RequestBody IdRequest<" + pk.javaType() + "> request) {\n"
                + "        " + appService + ".delete(request.id());\n"
                + "    }\n\n"
                + "    @Operation(summary = \"按主键查询" + escapeJava(table.comment()) + "\")\n"
                + "    @GetMapping(\"/detail\")\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":read\", resourceType = \"" + permPrefix + "\", resourceId = \"#id\")\n"
                + "    public " + entity + "Response getById(@RequestParam " + pk.javaType() + " id) {\n"
                + "        return " + entity + "Response.from(" + appService + ".getById(id));\n"
                + "    }\n\n"
                + "    @Operation(summary = \"分页查询" + escapeJava(table.comment()) + "\")\n"
                + "    @GetMapping(\"/page\")\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":read\", resourceType = \"" + permPrefix + "\")\n"
                + "    public PageResult<" + entity + "Response> page(\n"
                + "            @RequestParam(defaultValue = \"1\") @Positive long current,\n"
                + "            @RequestParam(defaultValue = \"20\") @Positive @Max(100) long size) {\n"
                + "        return " + appService + ".page(new " + entity + "PageQuery(current, size))\n"
                + "                .map(" + entity + "Response::from);\n"
                + "    }\n\n"
                + "    // @chaos-preserve-start:controller-endpoints\n"
                + "    // @chaos-preserve-end:controller-endpoints\n"
                + "}\n";
    }

    private static String renderLayeredVo(GenerationRequest req, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        List<ColumnModel> all = new ArrayList<>();
        all.add(pk);
        all.addAll(bizCols);
        Set<String> imports = collectImports(all);
        imports.add("io.swagger.v3.oas.annotations.media.Schema");
        imports.add(req.basePackage() + ".entity." + table.entityName() + "Entity");
        collectViewAnnotationImports(all, imports);
        boolean hasComponentAnnotations = all.stream()
                .anyMatch(c -> c.dictType().isPresent() || c.sensitiveStrategy().isPresent());
        StringBuilder sb = new StringBuilder("package ").append(req.basePackage()).append(".model.vo;\n\n");
        appendImports(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("展示视图对象。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("@Schema(description = \"").append(escapeJava(table.comment())).append("视图\")\n")
                .append("public record ").append(table.entityName()).append("VO(");
        if (hasComponentAnnotations) {
            sb.append('\n');
            for (int i = 0; i < all.size(); i++) {
                ColumnModel col = all.get(i);
                sb.append("        ");
                appendViewComponentAnnotations(sb, col);
                sb.append(col.javaType()).append(' ').append(col.fieldName())
                        .append(i + 1 < all.size() ? ",\n" : "\n");
            }
        } else {
            appendParamList(sb, all);
        }
        sb.append(") {\n\n    public static ").append(table.entityName()).append("VO fromEntity(")
                .append(table.entityName()).append("Entity entity) {\n        return new ")
                .append(table.entityName()).append("VO(");
        for (int i = 0; i < all.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("entity.get").append(upperFirst(all.get(i).fieldName())).append("()");
        }
        sb.append(");\n    }\n}\n");
        return sb.toString();
    }

    private static String renderLayeredService(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        return "package " + req.basePackage() + ".service;\n\n"
                + "import com.chaos.core.result.PageResult;\n"
                + "import " + req.basePackage() + ".model.dto." + entity + "DTO;\n"
                + "import " + req.basePackage() + ".model.dto.Update" + entity + "DTO;\n"
                + "import " + req.basePackage() + ".model.query." + entity + "PageQuery;\n"
                + "import " + req.basePackage() + ".model.vo." + entity + "VO;\n\n"
                + "/**\n * " + doc(table.comment()) + "业务服务接口。\n *\n * @author " + req.author() + "\n * @since 1.0.0\n */\n"
                + "public interface " + entity + "Service {\n\n"
                + "    " + entity + "VO create(" + entity + "DTO dto);\n\n"
                + "    " + entity + "VO update(Update" + entity + "DTO dto);\n\n"
                + "    " + entity + "VO getById(" + pk.javaType() + " id);\n\n"
                + "    PageResult<" + entity + "VO> page(" + entity + "PageQuery query);\n\n"
                + "    void deleteById(" + pk.javaType() + " id);\n"
                + "}\n";
    }

    private static String renderLayeredServiceImpl(GenerationRequest req, TableModel table) {
        // 字段与变量名与类型名一致（开发规范 4）
        String mapperVar = lowerFirst(table.entityName()) + "Mapper";
        String entityVar = lowerFirst(table.entityName()) + "Entity";
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        StringBuilder setters = new StringBuilder();
        for (ColumnModel col : bizCols) {
            setters.append("        ").append(entityVar).append(".set").append(upperFirst(col.fieldName()))
                    .append("(dto.").append(col.fieldName()).append("());\n");
        }
        String updateCall = table.hasVersionColumn()
                ? "        int updated = " + mapperVar + ".updateById(" + entityVar + ");\n"
                + "        if (updated == 0) {\n"
                + "            throw new BizException(CommonErrorCode.CONFLICT);\n"
                + "        }\n"
                : "        " + mapperVar + ".updateById(" + entityVar + ");\n";
        String queryWrapperBlock = pageFilterWrapper(entity + "Entity", table);
        return "package " + req.basePackage() + ".service.impl;\n\n"
                + "import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;\n"
                + "import com.baomidou.mybatisplus.extension.plugins.pagination.Page;\n"
                + "import com.chaos.audit.operation.OperationLog;\n"
                + "import com.chaos.core.exception.BizException;\n"
                + "import com.chaos.core.exception.CommonErrorCode;\n"
                + "import com.chaos.core.result.PageQuery;\n"
                + "import com.chaos.core.result.PageResult;\n"
                + "import " + req.basePackage() + ".entity." + entity + "Entity;\n"
                + "import " + req.basePackage() + ".mapper." + entity + "Mapper;\n"
                + "import " + req.basePackage() + ".model.dto." + entity + "DTO;\n"
                + "import " + req.basePackage() + ".model.dto.Update" + entity + "DTO;\n"
                + "import " + req.basePackage() + ".model.query." + entity + "PageQuery;\n"
                + "import " + req.basePackage() + ".model.vo." + entity + "VO;\n"
                + "import " + req.basePackage() + ".service." + entity + "Service;\n"
                + "import java.util.List;\n"
                + "import org.springframework.stereotype.Service;\n"
                + "import org.springframework.transaction.annotation.Transactional;\n"
                + "// @chaos-preserve-start:custom-imports\n"
                + "// @chaos-preserve-end:custom-imports\n\n"
                + "/**\n * " + doc(table.comment()) + "传统分层业务服务实现。\n *\n * @author " + req.author() + "\n * @since 1.0.0\n */\n"
                + "@Service\n"
                + "public class " + entity + "ServiceImpl implements " + entity + "Service {\n\n"
                + "    private final " + entity + "Mapper " + mapperVar + ";\n\n"
                + "    public " + entity + "ServiceImpl(" + entity + "Mapper " + mapperVar + ") {\n"
                + "        this." + mapperVar + " = " + mapperVar + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    @Transactional(rollbackFor = Exception.class)\n"
                + operationLog(table, "create", "新增" + spelText(table.comment()) + " #{#result?." + pk.fieldName() + "()}")
                + "    public " + entity + "VO create(" + entity + "DTO dto) {\n"
                + "        " + entity + "Entity " + entityVar + " = new " + entity + "Entity();\n"
                + setters
                + "        " + mapperVar + ".insert(" + entityVar + ");\n"
                + "        return " + entity + "VO.fromEntity(" + entityVar + ");\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    @Transactional(rollbackFor = Exception.class)\n"
                + operationLog(table, "update", "更新" + spelText(table.comment()) + " #{#dto." + pk.fieldName() + "()}")
                + "    public " + entity + "VO update(Update" + entity + "DTO dto) {\n"
                + "        " + entity + "Entity " + entityVar + " = " + mapperVar + ".selectById(dto." + pk.fieldName() + "());\n"
                + "        if (" + entityVar + " == null) {\n"
                + "            throw new BizException(CommonErrorCode.NOT_FOUND);\n"
                + "        }\n"
                + setters
                + updateCall
                + "        return " + entity + "VO.fromEntity(" + entityVar + ");\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    @Transactional(readOnly = true)\n"
                + "    public " + entity + "VO getById(" + pk.javaType() + " id) {\n"
                + "        " + entity + "Entity " + entityVar + " = " + mapperVar + ".selectById(id);\n"
                + "        if (" + entityVar + " == null) {\n"
                + "            throw new BizException(CommonErrorCode.NOT_FOUND);\n"
                + "        }\n"
                + "        return " + entity + "VO.fromEntity(" + entityVar + ");\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    @Transactional(readOnly = true)\n"
                + "    public PageResult<" + entity + "VO> page(" + entity + "PageQuery query) {\n"
                + "        PageQuery pageQuery = query.toPageQuery();\n"
                + queryWrapperBlock
                + "        Page<" + entity + "Entity> resultPage = " + mapperVar + ".selectPage(\n"
                + "                Page.of(pageQuery.pageNo(), pageQuery.pageSize()),\n"
                + "                wrapper);\n"
                + "        List<" + entity + "VO> records = resultPage.getRecords().stream()\n"
                + "                .map(" + entity + "VO::fromEntity)\n"
                + "                .toList();\n"
                + "        return new PageResult<>(records, resultPage.getTotal(), resultPage.getCurrent(), resultPage.getSize());\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    @Transactional(rollbackFor = Exception.class)\n"
                + operationLog(table, "delete", "删除" + spelText(table.comment()) + " #{#id}")
                + "    public void deleteById(" + pk.javaType() + " id) {\n"
                + "        " + mapperVar + ".deleteById(id);\n"
                + "    }\n\n"
                + "    // @chaos-preserve-start:service-methods\n"
                + "    // @chaos-preserve-end:service-methods\n"
                + "}\n";
    }

    private static String renderLayeredController(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        String restPath = req.namingStrategy().entityToRestPath(entity);
        String permPrefix = lowerFirst(entity);
        // 字段名与类型名一致（开发规范 4：OrderService orderService）
        String service = lowerFirst(entity) + "Service";
        return "package " + req.basePackage() + ".controller;\n\n"
                + "import com.chaos.core.request.IdRequest;\n"
                + "import com.chaos.core.result.PageResult;\n"
                + "import " + req.basePackage() + ".model.dto." + entity + "DTO;\n"
                + "import " + req.basePackage() + ".model.dto.Update" + entity + "DTO;\n"
                + "import " + req.basePackage() + ".model.query." + entity + "PageQuery;\n"
                + "import " + req.basePackage() + ".model.vo." + entity + "VO;\n"
                + "import " + req.basePackage() + ".service." + entity + "Service;\n"
                + "import com.chaos.security.annotation.RequireAccess;\n"
                + "import com.chaos.web.idempotent.Idempotent;\n"
                + "import io.swagger.v3.oas.annotations.Operation;\n"
                + "import io.swagger.v3.oas.annotations.tags.Tag;\n"
                + "import jakarta.validation.Valid;\n"
                + "import jakarta.validation.constraints.Max;\n"
                + "import jakarta.validation.constraints.Positive;\n"
                + "import org.springframework.validation.annotation.Validated;\n"
                + "import org.springframework.web.bind.annotation.GetMapping;\n"
                + "import org.springframework.web.bind.annotation.PostMapping;\n"
                + "import org.springframework.web.bind.annotation.RequestBody;\n"
                + "import org.springframework.web.bind.annotation.RequestMapping;\n"
                + "import org.springframework.web.bind.annotation.RequestParam;\n"
                + "import org.springframework.web.bind.annotation.RestController;\n"
                + "// @chaos-preserve-start:custom-imports\n"
                + "// @chaos-preserve-end:custom-imports\n\n"
                + "/**\n * " + doc(table.comment()) + "分层 CRUD 控制器。\n *\n * @author " + req.author() + "\n * @since 1.0.0\n */\n"
                + "@Tag(name = \"" + escapeJava(table.comment()) + "管理\")\n"
                + "@Validated\n"
                + "@RestController\n"
                + "@RequestMapping(\"/api/" + restPath + "\")\n"
                + "public class " + entity + "Controller {\n\n"
                + "    private final " + entity + "Service " + service + ";\n\n"
                + "    public " + entity + "Controller(" + entity + "Service " + service + ") {\n"
                + "        this." + service + " = " + service + ";\n"
                + "    }\n\n"
                + "    @Operation(summary = \"新增" + escapeJava(table.comment()) + "\")\n"
                + "    @PostMapping(\"/create\")\n"
                + "    @Idempotent\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":create\", resourceType = \"" + permPrefix + "\")\n"
                + "    public " + entity + "VO create(@Valid @RequestBody " + entity + "DTO dto) {\n"
                + "        return " + service + ".create(dto);\n"
                + "    }\n\n"
                + "    @Operation(summary = \"更新" + escapeJava(table.comment()) + "\")\n"
                + "    @PostMapping(\"/update\")\n"
                + "    @Idempotent\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":update\", resourceType = \"" + permPrefix
                + "\", resourceId = \"#dto." + pk.fieldName() + "\")\n"
                + "    public " + entity + "VO update(@Valid @RequestBody Update" + entity + "DTO dto) {\n"
                + "        return " + service + ".update(dto);\n"
                + "    }\n\n"
                + "    @Operation(summary = \"查询" + escapeJava(table.comment()) + "详情\")\n"
                + "    @GetMapping(\"/detail\")\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":read\", resourceType = \"" + permPrefix + "\", resourceId = \"#id\")\n"
                + "    public " + entity + "VO getById(@RequestParam " + pk.javaType() + " id) {\n"
                + "        return " + service + ".getById(id);\n"
                + "    }\n\n"
                + "    @Operation(summary = \"分页查询" + escapeJava(table.comment()) + "\")\n"
                + "    @GetMapping(\"/page\")\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":read\", resourceType = \"" + permPrefix + "\")\n"
                + "    public PageResult<" + entity + "VO> page(\n"
                + "            @RequestParam(defaultValue = \"1\") @Positive long current,\n"
                + "            @RequestParam(defaultValue = \"20\") @Positive @Max(100) long size) {\n"
                + "        return " + service + ".page(new " + entity + "PageQuery(current, size));\n"
                + "    }\n\n"
                + "    @Operation(summary = \"删除" + escapeJava(table.comment()) + "\")\n"
                + "    @PostMapping(\"/delete\")\n"
                + "    @Idempotent\n"
                + "    @RequireAccess(action = \"" + permPrefix + ":delete\", resourceType = \"" + permPrefix + "\", resourceId = \"#request.id\")\n"
                + "    public void deleteById(@RequestBody IdRequest<" + pk.javaType() + "> request) {\n"
                + "        " + service + ".deleteById(request.id());\n"
                + "    }\n\n"
                + "    // @chaos-preserve-start:controller-endpoints\n"
                + "    // @chaos-preserve-end:controller-endpoints\n"
                + "}\n";
    }

    private static String renderDddApplicationServiceTest(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        String repositoryVar = lowerFirst(entity) + "Repository";
        String queryRepositoryVar = lowerFirst(entity) + "QueryRepository";
        String appServiceVar = lowerFirst(entity) + "ApplicationService";
        Set<String> imports = collectImports(bizCols);
        if (!pk.javaImport().isEmpty()) {
            imports.add(pk.javaImport());
        }
        imports.add("com.chaos.core.exception.BizException");
        imports.add(req.basePackage() + ".application.command.Create" + entity + "Command");
        imports.add(applicationPortPackage(req) + "." + entity + "QueryRepository");
        imports.add(req.basePackage() + ".application.result." + entity + "Result");
        imports.add(domainPackage(req, entity) + "." + entity);
        imports.add(repositoryPackage(req) + "." + entity + "Repository");
        imports.add("com.chaos.service.event.DomainEventPublisher");
        imports.add("com.chaos.service.transaction.TransactionExecutor");
        imports.add("java.util.Optional");
        imports.add("java.util.function.Supplier");
        imports.add("org.junit.jupiter.api.BeforeEach");
        imports.add("org.junit.jupiter.api.Test");
        imports.add("org.junit.jupiter.api.extension.ExtendWith");
        imports.add("org.mockito.Mock");
        imports.add("org.mockito.junit.jupiter.MockitoExtension");

        String pkSample = sampleJavaLiteral(pk);
        StringBuilder sampleArgs = new StringBuilder();
        for (int i = 0; i < bizCols.size(); i++) {
            if (i > 0) {
                sampleArgs.append(", ");
            }
            sampleArgs.append(sampleJavaLiteral(bizCols.get(i)));
        }

        StringBuilder sb = new StringBuilder("package ").append(applicationServicePackage(req)).append(";\n\n");
        sb.append("import static org.assertj.core.api.Assertions.assertThat;\n")
                .append("import static org.assertj.core.api.Assertions.assertThatThrownBy;\n")
                .append("import static org.mockito.ArgumentMatchers.any;\n")
                .append("import static org.mockito.Mockito.doAnswer;\n")
                .append("import static org.mockito.Mockito.lenient;\n")
                .append("import static org.mockito.Mockito.verify;\n")
                .append("import static org.mockito.Mockito.when;\n\n");
        appendImportsWithPreserveRegion(sb, imports);
        sb.append("/**\n * {@link ").append(entity).append("ApplicationService} 应用服务单元测试。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("@ExtendWith(MockitoExtension.class)\n")
                .append("class ").append(entity).append("ApplicationServiceTest {\n\n")
                .append("    @Mock\n    private ").append(entity).append("Repository ").append(repositoryVar).append(";\n\n")
                .append("    @Mock\n    private ").append(entity).append("QueryRepository ").append(queryRepositoryVar).append(";\n\n")
                .append("    @Mock\n    private TransactionExecutor transactionExecutor;\n\n")
                .append("    @Mock\n    private DomainEventPublisher domainEventPublisher;\n\n")
                .append("    private ").append(entity).append("ApplicationService ").append(appServiceVar).append(";\n\n")
                .append("    @BeforeEach\n")
                .append("    void setUp() {\n")
                .append("        lenient().when(transactionExecutor.execute(any(Supplier.class)))\n")
                .append("                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());\n")
                .append("        ").append(appServiceVar).append(" = new ").append(entity).append("ApplicationService(")
                .append(repositoryVar).append(", ").append(queryRepositoryVar).append(", transactionExecutor, domainEventPublisher);\n")
                .append("    }\n\n")
                .append("    @Test\n")
                .append("    void shouldCreateAndPublishDomainEvents() {\n")
                .append("        doAnswer(invocation -> {\n")
                .append("            ").append(entity).append(" aggregate = invocation.getArgument(0);\n")
                .append("            aggregate.markPersisted(").append(pkSample).append(");\n")
                .append("            return null;\n")
                .append("        }).when(").append(repositoryVar).append(").save(any(").append(entity).append(".class));\n\n")
                .append("        ").append(entity).append("Result result = ").append(appServiceVar)
                .append(".create(new Create").append(entity).append("Command(").append(sampleArgs).append("));\n\n")
                .append("        assertThat(result.").append(pk.fieldName()).append("()).isEqualTo(").append(pkSample).append(");\n")
                .append("        verify(domainEventPublisher).publishAll(any());\n")
                .append("    }\n\n")
                .append("    @Test\n")
                .append("    void shouldThrowNotFoundWhenAggregateDoesNotExist() {\n")
                .append("        when(").append(queryRepositoryVar).append(".findResultById(").append(pkSample)
                .append(")).thenReturn(Optional.empty());\n\n")
                .append("        assertThatThrownBy(() -> ").append(appServiceVar).append(".getById(").append(pkSample).append("))\n")
                .append("                .isInstanceOf(BizException.class);\n")
                .append("    }\n\n")
                .append("    // @chaos-preserve-start:custom-tests\n")
                .append("    // @chaos-preserve-end:custom-tests\n")
                .append("}\n");
        return sb.toString();
    }

    private static String renderLayeredServiceImplTest(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        String mapperVar = lowerFirst(entity) + "Mapper";
        String serviceVar = lowerFirst(entity) + "Service";
        Set<String> imports = collectImports(bizCols);
        if (!pk.javaImport().isEmpty()) {
            imports.add(pk.javaImport());
        }
        imports.add("com.chaos.core.exception.BizException");
        imports.add(req.basePackage() + ".entity." + entity + "Entity");
        imports.add(req.basePackage() + ".mapper." + entity + "Mapper");
        imports.add(req.basePackage() + ".model.dto." + entity + "DTO");
        imports.add(req.basePackage() + ".model.vo." + entity + "VO");
        imports.add(req.basePackage() + ".service.impl." + entity + "ServiceImpl");
        imports.add("org.junit.jupiter.api.BeforeEach");
        imports.add("org.junit.jupiter.api.Test");
        imports.add("org.junit.jupiter.api.extension.ExtendWith");
        imports.add("org.mockito.Mock");
        imports.add("org.mockito.junit.jupiter.MockitoExtension");

        String pkSample = sampleJavaLiteral(pk);
        StringBuilder sampleArgs = new StringBuilder();
        for (int i = 0; i < bizCols.size(); i++) {
            if (i > 0) {
                sampleArgs.append(", ");
            }
            sampleArgs.append(sampleJavaLiteral(bizCols.get(i)));
        }

        StringBuilder sb = new StringBuilder("package ").append(req.basePackage()).append(".service;\n\n");
        sb.append("import static org.assertj.core.api.Assertions.assertThat;\n")
                .append("import static org.assertj.core.api.Assertions.assertThatThrownBy;\n")
                .append("import static org.mockito.ArgumentMatchers.any;\n")
                .append("import static org.mockito.Mockito.doAnswer;\n")
                .append("import static org.mockito.Mockito.verify;\n")
                .append("import static org.mockito.Mockito.when;\n\n");
        appendImportsWithPreserveRegion(sb, imports);
        sb.append("/**\n * {@link ").append(entity).append("ServiceImpl} 业务服务单元测试。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("@ExtendWith(MockitoExtension.class)\n")
                .append("class ").append(entity).append("ServiceImplTest {\n\n")
                .append("    @Mock\n    private ").append(entity).append("Mapper ").append(mapperVar).append(";\n\n")
                .append("    private ").append(entity).append("Service ").append(serviceVar).append(";\n\n")
                .append("    @BeforeEach\n")
                .append("    void setUp() {\n")
                .append("        ").append(serviceVar).append(" = new ").append(entity).append("ServiceImpl(")
                .append(mapperVar).append(");\n")
                .append("    }\n\n")
                .append("    @Test\n")
                .append("    void shouldCreateAndReturnVo() {\n")
                .append("        doAnswer(invocation -> {\n")
                .append("            ").append(entity).append("Entity entity = invocation.getArgument(0);\n")
                .append("            entity.set").append(upperFirst(pk.fieldName())).append("(").append(pkSample).append(");\n")
                .append("            return 1;\n")
                .append("        }).when(").append(mapperVar).append(").insert(any(").append(entity).append("Entity.class));\n\n")
                .append("        ").append(entity).append("VO vo = ").append(serviceVar)
                .append(".create(new ").append(entity).append("DTO(").append(sampleArgs).append("));\n\n")
                .append("        assertThat(vo.").append(pk.fieldName()).append("()).isEqualTo(").append(pkSample).append(");\n")
                .append("        verify(").append(mapperVar).append(").insert(any(").append(entity).append("Entity.class));\n")
                .append("    }\n\n")
                .append("    @Test\n")
                .append("    void shouldThrowNotFoundWhenEntityDoesNotExist() {\n")
                .append("        when(").append(mapperVar).append(".selectById(").append(pkSample).append(")).thenReturn(null);\n\n")
                .append("        assertThatThrownBy(() -> ").append(serviceVar).append(".getById(").append(pkSample).append("))\n")
                .append("                .isInstanceOf(BizException.class);\n")
                .append("    }\n\n")
                .append("    // @chaos-preserve-start:custom-tests\n")
                .append("    // @chaos-preserve-end:custom-tests\n")
                .append("}\n");
        return sb.toString();
    }

    private static String sampleJavaLiteral(ColumnModel col) {
        return switch (col.javaType()) {
            case "String" -> "\"sample-" + col.fieldName() + "\"";
            case "Long" -> "1L";
            case "Integer" -> "1";
            case "Short" -> "(short) 1";
            case "Byte" -> "(byte) 1";
            case "Double" -> "1.0d";
            case "Float" -> "1.0f";
            case "Boolean" -> "Boolean.TRUE";
            case "BigDecimal" -> "BigDecimal.TEN";
            case "Instant" -> "Instant.parse(\"2026-05-25T00:00:00Z\")";
            case "LocalDate" -> "LocalDate.of(2026, 5, 25)";
            case "LocalTime" -> "LocalTime.of(12, 0)";
            case "LocalDateTime" -> "LocalDateTime.of(2026, 5, 25, 12, 0)";
            case "byte[]" -> "new byte[0]";
            default -> "null";
        };
    }

    private static List<ColumnModel> editableColumns(TableModel table) {
        List<ColumnModel> editable = table.columns().stream().filter(ColumnModel::isBusinessEditable).toList();
        return editable.isEmpty()
                ? table.columns().stream().filter(c -> !c.primaryKey()).toList()
                : editable;
    }

    private static List<ColumnModel> filterableColumns(TableModel table) {
        return table.columns().stream()
                .filter(ColumnModel::isPageFilterCandidate)
                .limit(MAX_PAGE_QUERY_FILTERS)
                .toList();
    }

    private static Set<String> collectImports(List<ColumnModel> columns) {
        Set<String> imports = new TreeSet<>();
        for (ColumnModel col : columns) {
            if (!col.javaImport().isEmpty()) {
                imports.add(col.javaImport());
            }
        }
        return imports;
    }

    private static void appendImports(StringBuilder sb, Set<String> imports) {
        for (String imp : imports) {
            sb.append("import ").append(imp).append(";\n");
        }
        if (!imports.isEmpty()) {
            sb.append('\n');
        }
    }

    private static void appendImportsWithPreserveRegion(StringBuilder sb, Set<String> imports) {
        for (String imp : imports) {
            sb.append("import ").append(imp).append(";\n");
        }
        sb.append("// @chaos-preserve-start:custom-imports\n")
                .append("// @chaos-preserve-end:custom-imports\n\n");
    }

    private static void appendParamList(StringBuilder sb, List<ColumnModel> cols) {
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(cols.get(i).javaType()).append(' ').append(cols.get(i).fieldName());
        }
    }

    private static String upperFirst(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String lowerFirst(String s) {
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    /**
     * 生成 {@code @OperationLog} 注解：模块取实体名首字母小写（与权限前缀一致），描述引用返回值或参数。
     */
    private static String operationLog(TableModel table, String action, String description) {
        return "    @OperationLog(module = \"" + lowerFirst(table.entityName()) + "\", action = \"" + action
                + "\", description = \"" + escapeJava(description) + "\")\n";
    }

    /**
     * 转义写入 Java 字符串字面量的不可信文本：反斜杠先成对转义，使“反斜杠 + u”不再构成 Unicode 转义；
     * 换行等控制字符改写为转义序列或空格，避免字面量被截断。
     */
    private static String escapeJava(String s) {
        return SourceText.escapeJavaString(s);
    }

    /**
     * 转义写入 Javadoc 的不可信文本（表/列注释、表名），防止 {@code *}{@code /} 或 Unicode 转义提前闭合注释注入代码。
     */
    private static String doc(String s) {
        return SourceText.escapeJavadoc(s);
    }

    /**
     * 转义写入 {@code @OperationLog} 描述模板的不可信文本，防止注释中的 {@code #}{@code {...}} 被当作 SpEL 表达式求值。
     */
    private static String spelText(String s) {
        return SourceText.escapeSpelTemplateText(s);
    }

    private static String escapeXml(String s) {
        return SourceText.escapeXml(s);
    }

    /**
     * 待生成文件：目标路径、可被自定义模板覆盖的模板名，以及延迟执行的内置渲染器。
     */
    private record PlannedFile(String relativePath, String templateName, Supplier<String> builtInRenderer) {
    }
}
