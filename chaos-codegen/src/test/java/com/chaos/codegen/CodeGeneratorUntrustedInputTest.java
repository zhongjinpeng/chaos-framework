package com.chaos.codegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.codegen.naming.DefaultNamingStrategy;
import com.chaos.codegen.naming.JavaNames;
import com.chaos.codegen.schema.ColumnModel;
import com.chaos.codegen.schema.TableModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 来自 DDL/JDBC 的不可信表名、注释与命令行包名/作者不得注入生成源码或影响输出路径。
 *
 * @author Michael
 * @since 1.0.0
 */
class CodeGeneratorUntrustedInputTest {

    private static final String EVIL_TABLE_COMMENT = "订单*/ class EvilTable { } /* #{T(java.lang.Runtime).getRuntime()}";

    /**
     * 反斜杠加 u002a 在 javac 词法分析前会被还原为星号，与随后的斜杠一起闭合注释。
     */
    private static final String EVIL_COLUMN_COMMENT = "编号\\u002a/ class EvilColumn { } /\\u002a #{T(java.lang.Runtime).getRuntime()} \"q\nx";

    @TempDir
    Path tempDir;

    @Test
    void commentsShouldNotEscapeJavadocStringLiteralsOrSpelTemplates() {
        GenerationResult result = new CodeGenerator().generate(request(
                ArchitectureStyle.DDD, null, List.of(evilTable())));
        GenerationResult layered = new CodeGenerator().generate(request(
                ArchitectureStyle.LAYERED, null, List.of(evilTable())));

        List<GeneratedArtifact> artifacts = new java.util.ArrayList<>(result.artifacts());
        artifacts.addAll(layered.artifacts());
        assertThat(artifacts).isNotEmpty();
        for (GeneratedArtifact artifact : artifacts) {
            if (!artifact.relativePath().endsWith(".java")) {
                continue;
            }
            String code = codeOutsideCommentsAndLiterals(artifact.content());
            assertThat(code).as(artifact.relativePath()).doesNotContain("Evil");
            artifact.content().lines()
                    .filter(line -> line.contains("@OperationLog"))
                    .forEach(line -> assertThat(line).as(artifact.relativePath()).doesNotContain("#{T("));
        }
        String service = artifacts.stream()
                .filter(a -> a.relativePath().endsWith("TradeOrderApplicationService.java"))
                .findFirst().orElseThrow().content();
        assertThat(service).contains("# {T(java.lang.Runtime)").contains("#{#id}");
    }

    @Test
    void templateVariablesShouldExposeEscapedComments() throws Exception {
        Path tplDir = tempDir.resolve("tpl");
        Files.createDirectories(tplDir.resolve("ddd"));
        Files.writeString(tplDir.resolve("ddd/Controller.java.tpl"),
                "/** {{tableComment}} */\nclass C { String s = \"{{tableCommentLiteral}}\"; }\n",
                StandardCharsets.UTF_8);
        TableModel table = new TableModel("t_trade_order", "TradeOrder", "a*/\\u002a/\"<b>",
                List.of(new ColumnModel("id", "id", "Long", "", true, false, 0, "主键")));

        String controller = new CodeGenerator().generate(request(ArchitectureStyle.DDD, tplDir, List.of(table)))
                .artifacts().stream()
                .filter(a -> a.relativePath().endsWith("TradeOrderController.java"))
                .findFirst().orElseThrow().content();

        assertThat(controller)
                .startsWith("/** a*&#47;&#92;u002a/\"&lt;b&gt; */\n")
                .contains("String s = \"a*/\\\\u002a/\\\"<b>\";");
        assertThat(codeOutsideCommentsAndLiterals(controller)).isEqualTo("\nclass C { String s = ; }\n");
    }

    @Test
    void templateVariableValuesShouldNotBeExpandedAgain() throws Exception {
        Path tplDir = tempDir.resolve("tpl-reentrant");
        Files.createDirectories(tplDir.resolve("ddd"));
        Files.writeString(tplDir.resolve("ddd/Controller.java.tpl"),
                "/** {{tableComment}} */\nclass C { String t = \"{{tableName}}\"; String u = \"{{unknown}}\"; }\n",
                StandardCharsets.UTF_8);
        // 表注释里引用另一个转义规则不同的变量：逐变量循环替换时会被二次展开，闭合 Javadoc 并注入静态代码块
        TableModel table = new TableModel("t_trade_order", "TradeOrder",
                "{{tableCommentLiteral}} */ static { System.exit(1); } /* {{entityName}}",
                List.of(new ColumnModel("id", "id", "Long", "", true, false, 0, "主键")));

        String controller = new CodeGenerator().generate(request(ArchitectureStyle.DDD, tplDir, List.of(table)))
                .artifacts().stream()
                .filter(a -> a.relativePath().endsWith("TradeOrderController.java"))
                .findFirst().orElseThrow().content();

        assertThat(controller)
                .startsWith("/** {{tableCommentLiteral}} *&#47; static { System.exit(1); } /* {{entityName}} */\n")
                .contains("String u = \"{{unknown}}\";");
        assertThat(codeOutsideCommentsAndLiterals(controller))
                .isEqualTo("\nclass C { String t = ; String u = ; }\n");
    }

    @Test
    void substituteShouldReplaceInSinglePassAndKeepSpecialCharacters() {
        assertThat(CodeGenerator.substitute("{{a}}-{{b}}-{{a}}-{{missing}}",
                java.util.Map.of("a", "{{b}}$1\\", "b", "{{a}}")))
                .isEqualTo("{{b}}$1\\-{{a}}-{{b}}$1\\-{{missing}}");
    }

    @Test
    void customTemplateShouldLoopOverColumnsWithEscapedValues() throws Exception {
        Path tplDir = tempDir.resolve("tpl-columns");
        Files.createDirectories(tplDir.resolve("ddd"));
        Files.writeString(tplDir.resolve("ddd/Controller.java.tpl"), String.join("\n",
                "class {{entityName}}Row {",
                "{{#columns}}",
                "    /** {{columnComment}} */",
                "    {{#primaryKey}}@Id {{/primaryKey}}private {{javaType}} {{fieldName}}; // {{index}}",
                "{{/columns}}",
                "    static final String COLUMNS = \"{{#columns}}{{columnName}}{{^last}},{{/last}}{{/columns}}\";",
                "    static final String[] COMMENTS = {{{#editableColumns}}\"{{columnCommentLiteral}}\""
                        + "{{^last}}, {{/last}}{{/editableColumns}}};",
                "    void set{{#editableColumns}}{{#first}}{{fieldNameCapitalized}}{{/first}}{{/editableColumns}}() { }",
                "}",
                ""), StandardCharsets.UTF_8);
        // 列注释里放模板标记和上下文逃逸片段：既不能被二次解析，也不能跳出 Javadoc / 字符串字面量
        String evil = "{{tableName}} {{#columns}}x{{/columns}} */ static { System.exit(1); } /* \" + System.exit(2) + \" "
                + EVIL_COLUMN_COMMENT;
        TableModel table = new TableModel("t_trade_order", "TradeOrder", "订单", List.of(
                new ColumnModel("id", "id", "Long", "", true, false, 0, "主键"),
                new ColumnModel("order_no", "orderNo", "String", "", false, false, 64, evil),
                new ColumnModel("amount", "amount", "BigDecimal", "java.math.BigDecimal", false, true, 0, "金额")));

        String controller = new CodeGenerator().generate(request(ArchitectureStyle.DDD, tplDir, List.of(table)))
                .artifacts().stream()
                .filter(a -> a.relativePath().endsWith("TradeOrderController.java"))
                .findFirst().orElseThrow().content();

        assertThat(controller)
                .contains("    @Id private Long id; // 0\n")
                .contains("    private String orderNo; // 1\n")
                .contains("    private BigDecimal amount; // 2\n")
                .contains("COLUMNS = \"id,order_no,amount\";")
                .contains("/** {{tableName}} {{#columns}}x{{/columns}} *&#47; static { System.exit(1); } /* ")
                .contains("void setOrderNo() { }");
        assertThat(codeOutsideCommentsAndLiterals(controller).replaceAll("\\s+", " ")).isEqualTo(
                "class TradeOrderRow { @Id private Long id; private String orderNo; private BigDecimal amount; "
                        + "static final String COLUMNS = ; static final String[] COMMENTS = {, }; "
                        + "void setOrderNo() { } } ");
    }

    @Test
    void customTemplateShouldRejectMalformedBlocksAndUnsafeJavaType() throws Exception {
        TableModel table = new TableModel("t_trade_order", "TradeOrder", "订单",
                List.of(new ColumnModel("id", "id", "Long", "", true, false, 0, "主键")));
        for (String broken : List.of("{{#columns}}x", "{{/columns}}", "{{#columns}}{{#last}}{{/columns}}{{/last}}",
                "{{#nope}}x{{/nope}}")) {
            Path tplDir = Files.createTempDirectory(tempDir, "tpl-broken");
            Files.createDirectories(tplDir.resolve("ddd"));
            Files.writeString(tplDir.resolve("ddd/Controller.java.tpl"), broken, StandardCharsets.UTF_8);
            assertThatThrownBy(() -> new CodeGenerator().generate(
                    request(ArchitectureStyle.DDD, tplDir, List.of(table))))
                    .as(broken)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Controller.java.tpl");
        }

        Path tplDir = Files.createTempDirectory(tempDir, "tpl-type");
        Files.createDirectories(tplDir.resolve("ddd"));
        Files.writeString(tplDir.resolve("ddd/Controller.java.tpl"), "{{#columns}}{{javaType}}{{/columns}}",
                StandardCharsets.UTF_8);
        TableModel evilType = new TableModel("t_trade_order", "TradeOrder", "订单", List.of(
                new ColumnModel("id", "id", "Long", "", true, false, 0, "主键"),
                new ColumnModel("x", "x", "int x; static { System.exit(1); } int", "", false, false, 0, "x")));
        assertThatThrownBy(() -> new CodeGenerator().generate(
                request(ArchitectureStyle.DDD, tplDir, List.of(evilType))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a valid Java type");
    }

    @Test
    void namingStrategyShouldOnlyProduceJavaIdentifiers() {
        DefaultNamingStrategy naming = new DefaultNamingStrategy();
        assertThat(naming.tableToEntityName("../../etc/passwd")).isEqualTo("EtcPasswd");
        assertThat(naming.tableToEntityName("t_order.item$x")).isEqualTo("OrderItemX");
        assertThat(naming.tableToEntityName("2024_log")).isEqualTo("Table2024Log");
        assertThat(naming.columnToFieldName("class")).isEqualTo("classValue");
        assertThat(naming.columnToFieldName("1st_name")).isEqualTo("column1stName");
        assertThat(naming.columnToFieldName("user/../name")).isEqualTo("userName");
        assertThatThrownBy(() -> naming.tableToEntityName("/../"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> naming.columnToFieldName("__"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(JavaNames.isIdentifier("order")).isTrue();
        assertThat(JavaNames.isIdentifier("a.b")).isFalse();
        assertThat(JavaNames.isIdentifier("1a")).isFalse();
    }

    @Test
    void generatorShouldRejectInvalidEntityNameFromCustomModel() {
        TableModel table = new TableModel("t_x", "../Evil", "x",
                List.of(new ColumnModel("id", "id", "Long", "", true, false, 0, "主键")));

        assertThatThrownBy(() -> new CodeGenerator().generate(request(ArchitectureStyle.DDD, null, List.of(table))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a valid Java identifier");
    }

    @Test
    void requestShouldValidateBasePackageAndEscapeAuthor() {
        for (String pkg : List.of("com.acme/../x", "com..acme", "com.acme.", "com.class", "com.1acme", "com.ac\nme")) {
            assertThatThrownBy(() -> new GenerationRequest(tempDir, pkg, null, null, null, null, true, null, null,
                    List.of(), null))
                    .as(pkg)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        GenerationRequest defaults = new GenerationRequest(tempDir, "com.acme.order", null, null, null, null, true,
                null, null, List.of(), null);
        assertThat(defaults.author()).isNotBlank().isNotEqualTo("Michael");
        GenerationRequest evilAuthor = new GenerationRequest(tempDir, "com.acme.order", "x */ class Evil {", null,
                null, null, true, null, null, List.of(), null);
        assertThat(evilAuthor.author()).isEqualTo("x *&#47; class Evil {");
    }

    private GenerationRequest request(ArchitectureStyle style, Path templateDir, List<TableModel> tables) {
        return new GenerationRequest(tempDir.resolve("out"), "com.acme.trade", "tester", style,
                Set.of(ArtifactKind.ALL, ArtifactKind.API, ArtifactKind.TEST), OverwritePolicy.OVERWRITE, true,
                templateDir, new DefaultNamingStrategy(), tables, null);
    }

    private static TableModel evilTable() {
        return new TableModel("t_trade_order", "TradeOrder", EVIL_TABLE_COMMENT, List.of(
                new ColumnModel("id", "id", "Long", "", true, false, 0, EVIL_COLUMN_COMMENT),
                new ColumnModel("order_no", "orderNo", "String", "", false, false, 64, EVIL_COLUMN_COMMENT),
                new ColumnModel("remark", "remark", "String", "", false, true, 255, EVIL_TABLE_COMMENT)));
    }

    /**
     * 按 javac 词法规则（先还原 Unicode 转义）剔除注释与字符串/字符字面量，返回剩余的真实代码。
     */
    private static String codeOutsideCommentsAndLiterals(String source) {
        String src = translateUnicodeEscapes(source);
        StringBuilder code = new StringBuilder();
        int i = 0;
        while (i < src.length()) {
            char ch = src.charAt(i);
            if (src.startsWith("/*", i)) {
                int end = src.indexOf("*/", i + 2);
                i = end < 0 ? src.length() : end + 2;
            } else if (src.startsWith("//", i)) {
                int end = src.indexOf('\n', i);
                i = end < 0 ? src.length() : end;
            } else if (ch == '"' || ch == '\'') {
                int j = i + 1;
                while (j < src.length() && src.charAt(j) != ch) {
                    j += src.charAt(j) == '\\' ? 2 : 1;
                }
                i = j + 1;
            } else {
                code.append(ch);
                i++;
            }
        }
        return code.toString();
    }

    private static String translateUnicodeEscapes(String source) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < source.length()) {
            char ch = source.charAt(i);
            if (ch == '\\') {
                int backslashes = 0;
                for (int k = i - 1; k >= 0 && source.charAt(k) == '\\'; k--) {
                    backslashes++;
                }
                int u = i + 1;
                while (backslashes % 2 == 0 && u < source.length() && source.charAt(u) == 'u') {
                    u++;
                }
                if (u > i + 1 && u + 4 <= source.length()) {
                    sb.append((char) Integer.parseInt(source.substring(u, u + 4), 16));
                    i = u + 4;
                    continue;
                }
            }
            sb.append(ch);
            i++;
        }
        return sb.toString();
    }
}
