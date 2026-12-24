package com.chaos.codegen;

import static com.chaos.codegen.CodeGenerator.*;
import static com.chaos.codegen.CodeGeneratorDddRenderers.*;
import static com.chaos.codegen.CodeGeneratorLayeredRenderers.*;
import static com.chaos.codegen.CodeGeneratorSupport.*;

import com.chaos.codegen.schema.ColumnModel;
import com.chaos.codegen.schema.TableModel;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 单元测试骨架的代码渲染（由 {@link CodeGenerator} 调用）。
 *
 * @author Michael
 * @since 4.4.0
 */
final class CodeGeneratorTestRenderers {

    private CodeGeneratorTestRenderers() {
    }

    static String renderDddApplicationServiceTest(GenerationRequest req, TableModel table) {
        String entity = table.entityName();
        ColumnModel pk = table.primaryKeyColumn();
        List<ColumnModel> bizCols = editableColumns(table);
        String repositoryVar = lowerFirst(entity) + "Repository";
        String queriesVar = lowerFirst(entity) + "Queries";
        String appServiceVar = lowerFirst(entity) + "ApplicationService";
        Set<String> imports = collectImports(bizCols);
        if (!pk.javaImport().isEmpty()) {
            imports.add(pk.javaImport());
        }
        imports.add("com.chaos.core.exception.BizException");
        imports.add(req.basePackage() + ".application.command.Create" + entity + "Command");
        imports.add(applicationPortPackage(req) + "." + entity + "Queries");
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
                .append("    @Mock\n    private ").append(entity).append("Queries ").append(queriesVar).append(";\n\n")
                .append("    @Mock\n    private TransactionExecutor transactionExecutor;\n\n")
                .append("    @Mock\n    private DomainEventPublisher domainEventPublisher;\n\n")
                .append("    private ").append(entity).append("ApplicationService ").append(appServiceVar).append(";\n\n")
                .append("    @BeforeEach\n")
                .append("    void setUp() {\n")
                .append("        lenient().when(transactionExecutor.execute(any(Supplier.class)))\n")
                .append("                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());\n")
                .append("        ").append(appServiceVar).append(" = new ").append(entity).append("ApplicationService(")
                .append(repositoryVar).append(", ").append(queriesVar).append(", transactionExecutor, domainEventPublisher);\n")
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
                .append("        when(").append(queriesVar).append(".findResultById(").append(pkSample)
                .append(")).thenReturn(Optional.empty());\n\n")
                .append("        assertThatThrownBy(() -> ").append(appServiceVar).append(".getById(").append(pkSample).append("))\n")
                .append("                .isInstanceOf(BizException.class);\n")
                .append("    }\n\n")
                .append("    // @chaos-preserve-start:custom-tests\n")
                .append("    // @chaos-preserve-end:custom-tests\n")
                .append("}\n");
        return sb.toString();
    }

    static String renderLayeredServiceImplTest(GenerationRequest req, TableModel table) {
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

    static String sampleJavaLiteral(ColumnModel col) {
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
}
