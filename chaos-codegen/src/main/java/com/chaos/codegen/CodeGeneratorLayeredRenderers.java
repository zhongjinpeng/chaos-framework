package com.chaos.codegen;

import static com.chaos.codegen.CodeGenerator.*;
import static com.chaos.codegen.CodeGeneratorDddRenderers.*;
import static com.chaos.codegen.CodeGeneratorTestRenderers.*;
import static com.chaos.codegen.CodeGeneratorSupport.*;

import com.chaos.codegen.schema.ColumnModel;
import com.chaos.codegen.schema.TableModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 传统四层风格的代码渲染（由 {@link CodeGenerator} 调用）。
 *
 * @author Michael
 * @since 4.4.0
 */
final class CodeGeneratorLayeredRenderers {

    private CodeGeneratorLayeredRenderers() {
    }

    static String renderLayeredVo(GenerationRequest req, TableModel table) {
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

    static String renderLayeredService(GenerationRequest req, TableModel table) {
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

    static String renderLayeredServiceImpl(GenerationRequest req, TableModel table) {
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

    static String renderLayeredController(GenerationRequest req, TableModel table) {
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
}
