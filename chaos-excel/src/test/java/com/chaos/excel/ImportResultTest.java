package com.chaos.excel;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.importing.ImportRowError;
import com.chaos.excel.importer.ImportResult;
import com.chaos.excel.importer.SheetResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class ImportResultTest {

    @Test
    void shouldExposeDerivedStatisticsAndCacheErrorFile() {
        ImportRowError error = new ImportRowError(
                "试剂", 3, 1, "单位", "EXCEL_ENUM", "单位不在下拉列表中",
                Map.of(0, "氯化钠", 1, "kg"));
        ImportResult result = new ImportResult(
                "records.xlsx",
                2,
                1,
                1,
                List.of(error),
                false,
                Map.of("试剂", new SheetResult("试剂", 2, 1, 1, false)),
                Map.of("试剂", List.of("名称", "单位")));

        assertThat(result.hasErrors()).isTrue();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isPartialSuccess()).isTrue();
        assertThat(result.successRate()).isEqualTo(0.5);
        assertThat(result.collectedErrorCount()).isEqualTo(1);
        assertThat(result.errorsForSheet("试剂")).containsExactly(error);
        assertThat(result.errorsForSheet("仪器")).isEmpty();
        assertThat(result.sheet("试剂")).isPresent();
        assertThat(result.sheet("仪器")).isEmpty();

        Optional<ExcelFile> first = result.errorFile();
        Optional<ExcelFile> second = result.errorFile();
        assertThat(first).isPresent();
        assertThat(second).isSameAs(first);
    }

    /**
     * 错误报告回显的原始单元格以公式字符开头时原样保留，并以引号前缀样式阻断公式注入。
     */
    @Test
    void errorFileShouldKeepFormulaLikeTextIntactAndQuotePrefixed() throws Exception {
        ImportRowError error = new ImportRowError(
                "试剂", 3, 1, "单位", "EXCEL_ENUM", "=HYPERLINK(\"x\")",
                Map.of(0, "=cmd|' /C calc'!A0", 1, "-5"));
        ImportResult result = new ImportResult(
                "records.xlsx", 1, 0, 1, List.of(error), false,
                Map.of("试剂", new SheetResult("试剂", 1, 0, 1, false)),
                Map.of("试剂", List.of("名称", "单位")));

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        result.errorFile().orElseThrow().writeTo(output);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            Row row = workbook.getSheetAt(0).getRow(1);
            assertThat(row.getCell(2).getStringCellValue()).isEqualTo("=cmd|' /C calc'!A0");
            assertThat(row.getCell(2).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(row.getCell(3).getStringCellValue()).isEqualTo("-5");
            assertThat(row.getCell(3).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(row.getCell(5).getStringCellValue()).isEqualTo("=HYPERLINK(\"x\")");
            assertThat(row.getCell(5).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(row.getCell(4).getStringCellValue()).isEqualTo("单位");
            assertThat(row.getCell(4).getCellStyle().getQuotePrefixed()).isFalse();
        }
    }

    @Test
    void shouldTreatEmptyImportAsSuccessWithoutErrorFile() {
        ImportResult result = new ImportResult(
                "empty.xlsx", 0, 0, 0, List.of(), false, Map.of(), Map.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.isPartialSuccess()).isFalse();
        assertThat(result.successRate()).isEqualTo(1.0);
        assertThat(result.errorFile()).isEmpty();
    }
}
