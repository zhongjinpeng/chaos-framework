package com.chaos.codegen;

import static com.chaos.codegen.CodeGenerator.*;
import static com.chaos.codegen.CodeGeneratorLayeredRenderers.*;
import static com.chaos.codegen.CodeGeneratorTestRenderers.*;
import static com.chaos.codegen.CodeGeneratorSupport.*;

import com.chaos.codegen.schema.ColumnModel;
import com.chaos.codegen.schema.TableModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * DDD 风格与两种风格共用的持久化、请求、分页代码渲染（由 {@link CodeGenerator} 调用）。
 *
 * @author Michael
 * @since 1.0.0
 */
final class CodeGeneratorDddRenderers {

    private CodeGeneratorDddRenderers() {
    }

    static String renderDddAggregate(GenerationRequest req, TableModel table) {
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

    static void appendFieldAssignments(StringBuilder sb, List<ColumnModel> bizCols) {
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

    static String renderDddCreatedEvent(GenerationRequest req, TableModel table) {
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

    static String renderDddRepository(GenerationRequest req, TableModel table) {
        ColumnModel pk = table.primaryKeyColumn();
        String entity = table.entityName();
        return "package " + repositoryPackage(req) + ";\n\n"
                + "import " + domainPackage(req, entity) + "." + entity + ";\n"
                + "import com.chaos.domain.repository.Repository;\n"
                + "// @chaos-preserve-start:custom-imports\n"
                + "// @chaos-preserve-end:custom-imports\n\n"
                + "/**\n * " + doc(table.comment()) + "聚合写仓储端口。\n *\n"
                + " * <p>只按聚合整体读写（{@code findById}/{@code save}/{@code remove}），不承载分页和读视图；\n"
                + " * 列表与详情查询走应用层读端口 {@code " + entity + "Queries}。</p>\n *\n"
                + " * @author " + req.author() + "\n * @since 1.0.0\n */\n"
                + "public interface " + entity + "Repository extends Repository<" + entity + ", " + pk.javaType() + "> {\n\n"
                + "    // @chaos-preserve-start:repository-methods\n"
                + "    // @chaos-preserve-end:repository-methods\n"
                + "}\n";
    }

    static String renderPersistenceObject(String pkg, String className, String author, TableModel table) {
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
                        .append("\")}，\n     * 再替换此处与 Mapper XML 中的 typeHandler。读写该表的所有服务都要使用同样的 typeHandler。\n")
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

    static String renderMybatisMapper(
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

    static String renderMybatisMapperXml(String mapperFqcn, String poFqcn, TableModel table) {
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

    static Optional<ColumnModel> longVersionColumn(TableModel table) {
        return table.columns().stream()
                .filter(c -> "version".equalsIgnoreCase(c.columnName()) && "Long".equals(c.javaType()))
                .findFirst();
    }

    static String renderDddConverter(GenerationRequest req, TableModel table) {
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

    static String renderDddRepositoryImpl(GenerationRequest req, TableModel table) {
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
    static String renderDddQueries(GenerationRequest req, TableModel table) {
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
                .append("public interface ").append(entity).append("Queries {\n\n")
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
    static String renderDddQueriesImpl(GenerationRequest req, TableModel table) {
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
        imports.add(applicationPortPackage(req) + "." + entity + "Queries");
        imports.add(req.basePackage() + ".application.query." + entity + "PageQuery");
        imports.add(req.basePackage() + ".application.result." + entity + "Result");
        imports.add(req.basePackage() + ".infrastructure.persistence.converter." + entity + "Converter");
        imports.add(req.basePackage() + ".infrastructure.persistence.mapper." + entity + "Mapper");
        imports.add(req.basePackage() + ".infrastructure.persistence.po." + entity + "PO");
        imports.add("com.chaos.mybatis.support.PageResults");
        imports.add("java.util.Optional");
        imports.add("org.springframework.stereotype.Repository");

        StringBuilder sb = new StringBuilder("package ")
                .append(req.basePackage()).append(".infrastructure.persistence.query;\n\n");
        appendImportsWithPreserveRegion(sb, imports);
        sb.append("/**\n * ").append(doc(table.comment())).append("读侧查询 MyBatis-Plus 适配器实现。\n *\n * @author ")
                .append(req.author()).append("\n * @since 1.0.0\n */\n")
                .append("@Repository\n")
                .append("public class ").append(entity).append("QueriesImpl implements ")
                .append(entity).append("Queries {\n\n")
                .append("    private final ").append(entity).append("Mapper ").append(mapperVar).append(";\n\n")
                .append("    public ").append(entity).append("QueriesImpl(").append(entity).append("Mapper ")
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
    static String pageFilterWrapper(String rowType, TableModel table) {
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

    static String renderDddCreateCommand(GenerationRequest req, TableModel table) {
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

    static String renderDddUpdateCommand(GenerationRequest req, TableModel table) {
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

    static String renderPageQuery(String pkg, String author, TableModel table) {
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

    static String renderDddResult(GenerationRequest req, TableModel table) {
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

    static String renderDddResponse(GenerationRequest req, TableModel table) {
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

    static void collectViewAnnotationImports(List<ColumnModel> columns, Set<String> imports) {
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

    static void appendViewComponentAnnotations(StringBuilder sb, ColumnModel col) {
        col.dictType().ifPresent(dict -> sb.append("@Dict(\"").append(escapeJava(dict)).append("\") "));
        col.sensitiveStrategy().ifPresent(strategy -> sb.append("@Sensitive(SensitiveStrategy.").append(strategy).append(") "));
    }

    static String renderValidatedRequestRecord(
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

    static String renderDddApplicationService(GenerationRequest req, TableModel table) {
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
        String queriesVar = lowerFirst(entity) + "Queries";
        return "package " + applicationServicePackage(req) + ";\n\n"
                + "import com.chaos.audit.operation.OperationLog;\n"
                + "import com.chaos.core.exception.BizException;\n"
                + "import com.chaos.core.exception.CommonErrorCode;\n"
                + "import com.chaos.core.result.PageResult;\n"
                + "import " + req.basePackage() + ".application.command.Create" + entity + "Command;\n"
                + "import " + req.basePackage() + ".application.command.Update" + entity + "Command;\n"
                + "import " + applicationPortPackage(req) + "." + entity + "Queries;\n"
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
                + "    private final " + entity + "Queries " + queriesVar + ";\n"
                + "    private final TransactionExecutor transactionExecutor;\n"
                + "    private final DomainEventPublisher domainEventPublisher;\n\n"
                + "    public " + entity + "ApplicationService(\n"
                + "            " + entity + "Repository " + repositoryVar + ",\n"
                + "            " + entity + "Queries " + queriesVar + ",\n"
                + "            TransactionExecutor transactionExecutor,\n"
                + "            DomainEventPublisher domainEventPublisher) {\n"
                + "        this." + repositoryVar + " = " + repositoryVar + ";\n"
                + "        this." + queriesVar + " = " + queriesVar + ";\n"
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
                + "        return " + queriesVar + ".findResultById(id)\n"
                + "                .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND));\n"
                + "    }\n\n"
                + "    public PageResult<" + entity + "Result> page(" + entity + "PageQuery query) {\n"
                + "        return " + queriesVar + ".page(query);\n"
                + "    }\n\n"
                + "    // @chaos-preserve-start:app-methods\n"
                + "    // @chaos-preserve-end:app-methods\n"
                + "}\n";
    }

    static String renderDddController(GenerationRequest req, TableModel table) {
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
}
