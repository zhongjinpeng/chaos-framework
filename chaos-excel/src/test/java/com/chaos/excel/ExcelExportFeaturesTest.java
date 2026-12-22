package com.chaos.excel;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.excel.annotation.ExcelColumn;
import com.chaos.excel.export.ExportOptions;
import com.chaos.excel.export.ExportSheet;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.List;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class ExcelExportFeaturesTest {

    @Test
    void shouldExportMultipleSheetsAndSanitizeFormulaLikeText() throws Exception {
        ExcelDocument document = ExcelExports.write("export", List.of(
                ExportSheet.of("A", ExportRow.class, List.of(List.of(
                        new ExportRow("=SUM(A1)", 1),
                        new ExportRow("-12", 2),
                        new ExportRow("@user", 3)))),
                ExportSheet.of("B", ExportRow.class, List.of(List.of(
                        new ExportRow("normal", 2))))),
                ExportOptions.defaults().autoFilter(true));

        try (XSSFWorkbook workbook = new XSSFWorkbook(
                new ByteArrayInputStream(document.content()))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(2);
            Sheet first = workbook.getSheet("A");
            assertThat(first.getRow(0).getCell(0).getStringCellValue()).isEqualTo("文本");
            // 公式样式文本原样保存，通过单元格"引号前缀"样式强制按文本处理，而不是篡改数据追加单引号
            assertThat(first.getRow(1).getCell(0).getStringCellValue()).isEqualTo("=SUM(A1)");
            assertThat(first.getRow(1).getCell(0).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(first.getRow(2).getCell(0).getStringCellValue()).isEqualTo("-12");
            assertThat(first.getRow(2).getCell(0).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(first.getRow(3).getCell(0).getStringCellValue()).isEqualTo("@user");
            // 同一工作簿内复用同一个引号前缀样式，而不是每个单元格新建
            assertThat(first.getRow(3).getCell(0).getCellStyle().getIndex())
                    .isEqualTo(first.getRow(1).getCell(0).getCellStyle().getIndex());
            assertThat(first.getRow(1).getCell(1).getNumericCellValue()).isEqualTo(1);
            assertThat(workbook.getSheet("B").getRow(1).getCell(0).getStringCellValue())
                    .isEqualTo("normal");
            assertThat(workbook.getSheet("B").getRow(1).getCell(0).getCellStyle().getQuotePrefixed()).isFalse();
        }
    }

    @Test
    void shouldNotCloseCallerOutputStreamWhenExportingBatches() {
        TrackingOutputStream output = new TrackingOutputStream();
        ExcelExports.writeBatches(output, ExportRow.class,
                List.of(List.of(new ExportRow("A", 1)), List.of(new ExportRow("B", 2))),
                new ExcelExports.WriteOptions("数据", true));

        assertThat(output.closed).isFalse();
        assertThat(output.size()).isGreaterThan(0);
    }

    /**
     * 单元格文本超过 XLSX 上限（32767 字符）时给出带 Sheet / 行 / 列定位的明确错误，而不是笼统的导出失败。
     */
    @Test
    void shouldRejectCellTextOverXlsxLimitWithLocation() {
        String tooLong = "x".repeat(32_768);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ExcelExports.write("export", List.of(
                        ExportSheet.of("A", ExportRow.class, List.of(List.of(
                                new ExportRow("ok", 1), new ExportRow(tooLong, 2))))),
                        ExportOptions.defaults()))
                .isInstanceOf(ExcelProcessingException.class)
                .hasMessageContaining("sheet 'A', row 3")
                .hasMessageContaining("32768 characters");
    }

    /**
     * 数字单元格只有 15 位有效数字：雪花 ID 与高精度金额写成文本，回读得到原值；普通数字仍是数字单元格。
     */
    @Test
    void shouldKeepLongIdsAndHighPrecisionDecimalsExact() throws Exception {
        PreciseRow precise = new PreciseRow(1934567890123456789L, new BigDecimal("-12345678901234567.89"));
        PreciseRow ordinary = new PreciseRow(123456789012345L, new BigDecimal("99.50"));
        ExcelDocument document = ExcelExports.write("export", List.of(
                ExportSheet.of("A", PreciseRow.class, List.of(List.of(precise, ordinary)))),
                ExportOptions.defaults());

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(document.content()))) {
            Sheet sheet = workbook.getSheet("A");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("1934567890123456789");
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("-12345678901234567.89");
            assertThat(sheet.getRow(2).getCell(0).getNumericCellValue()).isEqualTo(123456789012345d);
            assertThat(sheet.getRow(2).getCell(1).getNumericCellValue()).isEqualTo(99.5d);
        }
        try (ExcelImports.StagedFile staged = ExcelImports.stage("export.xlsx",
                new ByteArrayInputStream(document.content()), ExcelImports.Options.xlsx(document.content().length))) {
            List<PreciseRow> imported = ExcelImports.read(staged, PreciseRow.class);
            assertThat(imported.get(0).id).isEqualTo(precise.id);
            assertThat(imported.get(0).amount).isEqualByComparingTo(precise.amount);
            assertThat(imported.get(1).id).isEqualTo(ordinary.id);
        }
    }

    private static final class TrackingOutputStream extends ByteArrayOutputStream {
        private boolean closed;

        @Override
        public void close() {
            closed = true;
        }
    }

    public static class PreciseRow {
        @ExcelColumn(name = "ID", index = 0)
        private Long id;
        @ExcelColumn(name = "金额", index = 1)
        private BigDecimal amount;

        public PreciseRow() {
        }

        PreciseRow(Long id, BigDecimal amount) {
            this.id = id;
            this.amount = amount;
        }
    }

    public static class ExportRow {
        @ExcelColumn(name = "文本", index = 0)
        private String text;
        @ExcelColumn(name = "数量", index = 1)
        private Integer quantity;

        public ExportRow() {
        }

        ExportRow(String text, Integer quantity) {
            this.text = text;
            this.quantity = quantity;
        }
    }
}
