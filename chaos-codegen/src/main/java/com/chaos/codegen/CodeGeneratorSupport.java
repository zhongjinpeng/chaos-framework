package com.chaos.codegen;

import static com.chaos.codegen.CodeGenerator.*;
import static com.chaos.codegen.CodeGeneratorDddRenderers.*;
import static com.chaos.codegen.CodeGeneratorLayeredRenderers.*;
import static com.chaos.codegen.CodeGeneratorTestRenderers.*;

import com.chaos.codegen.schema.ColumnModel;
import com.chaos.codegen.schema.TableModel;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 代码渲染共用的列筛选、import 输出与转义工具（由 {@link CodeGenerator} 及各渲染类调用）。
 *
 * @author Michael
 * @since 4.4.0
 */
final class CodeGeneratorSupport {

    private CodeGeneratorSupport() {
    }

    static List<ColumnModel> editableColumns(TableModel table) {
        List<ColumnModel> editable = table.columns().stream().filter(ColumnModel::isBusinessEditable).toList();
        return editable.isEmpty()
                ? table.columns().stream().filter(c -> !c.primaryKey()).toList()
                : editable;
    }

    static List<ColumnModel> filterableColumns(TableModel table) {
        return table.columns().stream()
                .filter(ColumnModel::isPageFilterCandidate)
                .limit(MAX_PAGE_QUERY_FILTERS)
                .toList();
    }

    static Set<String> collectImports(List<ColumnModel> columns) {
        Set<String> imports = new TreeSet<>();
        for (ColumnModel col : columns) {
            if (!col.javaImport().isEmpty()) {
                imports.add(col.javaImport());
            }
        }
        return imports;
    }

    static void appendImports(StringBuilder sb, Set<String> imports) {
        for (String imp : imports) {
            sb.append("import ").append(imp).append(";\n");
        }
        if (!imports.isEmpty()) {
            sb.append('\n');
        }
    }

    static void appendImportsWithPreserveRegion(StringBuilder sb, Set<String> imports) {
        for (String imp : imports) {
            sb.append("import ").append(imp).append(";\n");
        }
        sb.append("// @chaos-preserve-start:custom-imports\n")
                .append("// @chaos-preserve-end:custom-imports\n\n");
    }

    static void appendParamList(StringBuilder sb, List<ColumnModel> cols) {
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(cols.get(i).javaType()).append(' ').append(cols.get(i).fieldName());
        }
    }

    static String upperFirst(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static String lowerFirst(String s) {
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    /**
     * 生成 {@code @OperationLog} 注解：模块取实体名首字母小写（与权限前缀一致），描述引用返回值或参数。
     */
    static String operationLog(TableModel table, String action, String description) {
        return "    @OperationLog(module = \"" + lowerFirst(table.entityName()) + "\", action = \"" + action
                + "\", description = \"" + escapeJava(description) + "\")\n";
    }

    /**
     * 转义写入 Java 字符串字面量的不可信文本：反斜杠先成对转义，使“反斜杠 + u”不再构成 Unicode 转义；
     * 换行等控制字符改写为转义序列或空格，避免字面量被截断。
     */
    static String escapeJava(String s) {
        return SourceText.escapeJavaString(s);
    }

    /**
     * 转义写入 Javadoc 的不可信文本（表/列注释、表名），防止 {@code *}{@code /} 或 Unicode 转义提前闭合注释注入代码。
     */
    static String doc(String s) {
        return SourceText.escapeJavadoc(s);
    }

    /**
     * 转义写入 {@code @OperationLog} 描述模板的不可信文本，防止注释中的 {@code #}{@code {...}} 被当作 SpEL 表达式求值。
     */
    static String spelText(String s) {
        return SourceText.escapeSpelTemplateText(s);
    }

    static String escapeXml(String s) {
        return SourceText.escapeXml(s);
    }
}
