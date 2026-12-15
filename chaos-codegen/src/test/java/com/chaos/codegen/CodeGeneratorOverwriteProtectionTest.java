package com.chaos.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.codegen.merge.GenerationManifest;
import com.chaos.codegen.schema.SqlDdlSchemaParser;
import com.chaos.codegen.schema.TableModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 代码生成器防误覆盖手工代码的行为测试。
 *
 * <p>覆盖 {@link OverwritePolicy#PRESERVE_REGIONS} 下基于 {@link GenerationManifest} 骨架指纹的判定：
 * 未修改的生成文件可随表结构演进更新，保护区外的手工修改与手写同名文件必须返回
 * {@link GeneratedArtifact.Action#CONFLICT} 且磁盘内容不变。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
class CodeGeneratorOverwriteProtectionTest {

    private static final String DDL = """
            CREATE TABLE t_invoice (
                id BIGINT PRIMARY KEY COMMENT '发票ID',
                invoice_no VARCHAR(64) NOT NULL COMMENT '发票号'
            ) COMMENT='电子发票';
            """;

    private static final String EVOLVED_DDL = DDL.replace(
            "invoice_no VARCHAR(64) NOT NULL COMMENT '发票号'",
            "invoice_no VARCHAR(64) NOT NULL COMMENT '发票号',\n    buyer_name VARCHAR(128) NULL COMMENT '购方名称'");

    private static final String PO = "src/main/java/com/acme/invoice/infrastructure/persistence/po/InvoicePO.java";

    private static final String AGGREGATE = "src/main/java/com/acme/invoice/domain/model/invoice/Invoice.java";

    @TempDir
    Path outputDir;

    private final CodeGenerator generator = new CodeGenerator();

    @Test
    void untouchedGeneratedFileWithoutRegionsShouldFollowSchemaEvolution() throws Exception {
        generate(DDL, OverwritePolicy.PRESERVE_REGIONS, false);
        assertThat(read(PO)).doesNotContain("@chaos-preserve-start");

        GenerationResult result = generate(EVOLVED_DDL, OverwritePolicy.PRESERVE_REGIONS, false);

        assertThat(action(result, PO)).isEqualTo(GeneratedArtifact.Action.UPDATE);
        assertThat(read(PO)).contains("private String buyerName;");
    }

    @Test
    void handWrittenFileAtGeneratedPathShouldConflictAndStayUntouched() throws Exception {
        String handWritten = "package com.acme.invoice.infrastructure.persistence.po;\n\npublic class InvoicePO {\n}\n";
        write(PO, handWritten);

        GenerationResult result = generate(DDL, OverwritePolicy.PRESERVE_REGIONS, false);

        GeneratedArtifact conflict = artifact(result, PO);
        assertThat(conflict.action()).isEqualTo(GeneratedArtifact.Action.CONFLICT);
        assertThat(conflict.diff()).contains("+@TableName(\"t_invoice\")");
        assertThat(read(PO)).isEqualTo(handWritten);
    }

    @Test
    void manualEditOutsidePreserveRegionShouldConflict() throws Exception {
        generate(DDL, OverwritePolicy.PRESERVE_REGIONS, false);
        String edited = read(AGGREGATE).replace(
                "public class Invoice", "/** 手工补充的说明。 */\npublic class Invoice");
        write(AGGREGATE, edited);

        GenerationResult result = generate(EVOLVED_DDL, OverwritePolicy.PRESERVE_REGIONS, false);

        assertThat(action(result, AGGREGATE)).isEqualTo(GeneratedArtifact.Action.CONFLICT);
        assertThat(read(AGGREGATE)).isEqualTo(edited);
    }

    @Test
    void manualEditInsidePreserveRegionShouldMergeOnEveryRegeneration() throws Exception {
        generate(DDL, OverwritePolicy.PRESERVE_REGIONS, false);
        write(AGGREGATE, read(AGGREGATE)
                .replace(
                        "// @chaos-preserve-start:custom-imports\n",
                        "// @chaos-preserve-start:custom-imports\nimport java.math.RoundingMode;\n")
                .replace(
                        "// @chaos-preserve-start:domain-methods\n",
                        "// @chaos-preserve-start:domain-methods\n    public RoundingMode rounding() { return RoundingMode.HALF_UP; }\n"));

        assertThat(action(generate(EVOLVED_DDL, OverwritePolicy.PRESERVE_REGIONS, false), AGGREGATE))
                .isEqualTo(GeneratedArtifact.Action.UPDATE);
        // 第二次演进：清单记录的是合并后骨架，保护区内自定义 import 与自定义方法均不触发冲突
        assertThat(action(generate(DDL, OverwritePolicy.PRESERVE_REGIONS, false), AGGREGATE))
                .isEqualTo(GeneratedArtifact.Action.UPDATE);

        assertThat(read(AGGREGATE))
                .contains("import java.math.RoundingMode;")
                .contains("public RoundingMode rounding()")
                .doesNotContain("buyerName");
    }

    @Test
    void overwritePolicyShouldReplaceConflictingFileExplicitly() throws Exception {
        write(PO, "package com.acme.invoice.infrastructure.persistence.po;\n\npublic class InvoicePO {\n}\n");

        GenerationResult result = generate(DDL, OverwritePolicy.OVERWRITE, false);

        assertThat(action(result, PO)).isEqualTo(GeneratedArtifact.Action.UPDATE);
        assertThat(read(PO)).contains("@TableName(\"t_invoice\")");
        // 强制覆盖后进入清单，后续演进可正常更新
        assertThat(action(generate(EVOLVED_DDL, OverwritePolicy.PRESERVE_REGIONS, false), PO))
                .isEqualTo(GeneratedArtifact.Action.UPDATE);
    }

    @Test
    void dryRunShouldNotWriteManifest() {
        generate(DDL, OverwritePolicy.PRESERVE_REGIONS, true);

        assertThat(outputDir.resolve(GenerationManifest.RELATIVE_PATH)).doesNotExist();
    }

    @Test
    void manifestShouldBeDeterministicForVersionControl() throws Exception {
        generate(DDL, OverwritePolicy.PRESERVE_REGIONS, false);
        Path manifest = outputDir.resolve(GenerationManifest.RELATIVE_PATH);
        String first = Files.readString(manifest, StandardCharsets.UTF_8);

        generate(DDL, OverwritePolicy.PRESERVE_REGIONS, false);

        assertThat(Files.readString(manifest, StandardCharsets.UTF_8)).isEqualTo(first);
        List<String> keys = first.lines().filter(line -> !line.startsWith("#")).map(line -> line.split("=")[0]).toList();
        assertThat(keys).isSorted().contains(PO, AGGREGATE);
    }

    private GenerationResult generate(String ddl, OverwritePolicy policy, boolean dryRun) {
        List<TableModel> tables = new SqlDdlSchemaParser().parse(ddl);
        return generator.generate(new GenerationRequest(
                outputDir, "com.acme.invoice", "Michael", ArchitectureStyle.DDD,
                Set.of(ArtifactKind.ALL), policy, dryRun, null, null, tables, null));
    }

    private static GeneratedArtifact artifact(GenerationResult result, String relativePath) {
        return result.artifacts().stream()
                .filter(artifact -> artifact.relativePath().equals(relativePath))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未生成 " + relativePath));
    }

    private static GeneratedArtifact.Action action(GenerationResult result, String relativePath) {
        return artifact(result, relativePath).action();
    }

    private String read(String relativePath) throws Exception {
        return Files.readString(outputDir.resolve(relativePath), StandardCharsets.UTF_8);
    }

    private void write(String relativePath, String content) throws Exception {
        Path target = outputDir.resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content, StandardCharsets.UTF_8);
    }
}
