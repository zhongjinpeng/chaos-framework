package com.chaos.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.chaos.excel.annotation.ExcelColumn;
import com.chaos.excel.importer.ErrorPolicy;
import com.chaos.excel.importer.ImportPlan;
import com.chaos.excel.importer.ImportResult;
import com.chaos.excel.importer.SheetImportSpec;
import com.chaos.excel.internal.poi.PoiSheetReader;
import com.chaos.excel.mapping.CellKind;
import com.chaos.excel.mapping.CellValue;
import com.chaos.excel.mapping.RowMappingException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 直接构造 sheet XML 的导入防护测试：超大数字和异常行号来自构造文件，Excel 本身不会产生。
 */
class CraftedSheetXmlTest {

    @TempDir
    Path tempDir;

    @Test
    void hugeNumericCellBecomesCellErrorInsteadOfExhaustingCpu() throws Exception {
        Path file = write(rows(
                "<row r=\"1\">" + text("A1", "编号") + text("B1", "数量") + "</row>",
                "<row r=\"2\">" + text("A2", "bad-number") + "<c r=\"B2\"><v>1e1000000000</v></c></row>",
                "<row r=\"3\">" + text("A3", "bad-text") + text("B3", "1e1000000000") + "</row>",
                "<row r=\"4\">" + text("A4", "ok") + "<c r=\"B4\"><v>42</v></c></row>"));

        Map<Integer, Map<Integer, CellValue>> read = readRows(file, 1);
        assertThat(read.get(2).get(1).kind()).isEqualTo(CellKind.ERROR);
        assertThat(read.get(2).get(1).formattedValue()).isEqualTo("#NUM!");

        List<String> imported = new ArrayList<>();
        ImportPlan plan = ImportPlan.builder()
                .sheet(SheetImportSpec.builder("Data", BigRow.class)
                        .handler((row, rowNumber) -> imported.add(row.code + "=" + row.quantity))
                        .build())
                .errorPolicy(ErrorPolicy.collect(10))
                .build();
        ImportResult result = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            try (ExcelImports.StagedFile staged = ExcelImports.stage("crafted.xlsx",
                    new ByteArrayInputStream(Files.readAllBytes(file)),
                    ExcelImports.Options.xlsx(Math.toIntExact(Files.size(file))))) {
                return ExcelImports.execute(staged, plan);
            }
        });

        assertThat(imported).containsExactly("ok=42");
        assertThat(result.failedRows()).isEqualTo(2);
        assertThat(result.errors()).extracting(error -> error.rowNumber()).containsExactly(2, 3);
        assertThat(result.errors()).allSatisfy(
                error -> assertThat(error.code()).isEqualTo(RowMappingException.CODE_FORMAT));
    }

    @Test
    void missingRowNumbersContinueFromPreviousRow() throws Exception {
        Path file = write(rows(
                "<row r=\"1\">" + text("A1", "name") + "</row>",
                "<row>" + text(null, "alice") + "</row>",
                "<row r=\"5\">" + text("A5", "bob") + "</row>",
                "<row>" + text(null, "carol") + "</row>"));

        assertThat(readRows(file, 1)).containsOnlyKeys(2, 5, 6);
    }

    @Test
    void nonPositiveOrNonIncreasingRowNumbersAreRejected() throws Exception {
        for (String bad : List.of(
                "<row r=\"0\">" + text("A1", "x") + "</row>",
                "<row r=\"-3\">" + text("A1", "x") + "</row>",
                "<row r=\"1048577\">" + text("A1", "x") + "</row>",
                "<row r=\"3\">" + text("A3", "x") + "</row><row r=\"1\">" + text("A1", "name") + "</row>",
                "<row r=\"2\">" + text("A2", "x") + "</row><row r=\"2\">" + text("A2", "y") + "</row>")) {
            Path file = write(bad);
            assertThatThrownBy(() -> readRows(file, 1))
                    .as(bad)
                    .isInstanceOf(ExcelProcessingException.class)
                    .hasMessageContaining("row number");
        }
    }

    private static Map<Integer, Map<Integer, CellValue>> readRows(Path file, int headerRows) {
        Map<Integer, Map<Integer, CellValue>> result = new LinkedHashMap<>();
        PoiSheetReader.read(file, "Data", headerRows, 100, 10, result::put);
        return result;
    }

    private static String rows(String... rows) {
        return String.join("", rows);
    }

    private static String text(String reference, String value) {
        String ref = reference == null ? "" : " r=\"" + reference + "\"";
        return "<c" + ref + " t=\"inlineStr\"><is><t>" + value + "</t></is></c>";
    }

    private Path write(String sheetData) throws Exception {
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            workbook.createSheet("Data");
            workbook.write(plain);
        }
        String sheetXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<sheetData>" + sheetData + "</sheetData></worksheet>";
        ByteArrayOutputStream rewritten = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(plain.toByteArray()));
                ZipOutputStream out = new ZipOutputStream(rewritten)) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                byte[] data = in.readAllBytes();
                if (entry.getName().equals("xl/worksheets/sheet1.xml")) {
                    data = sheetXml.getBytes(StandardCharsets.UTF_8);
                }
                out.putNextEntry(new ZipEntry(entry.getName()));
                out.write(data);
                out.closeEntry();
            }
        }
        Path file = Files.createTempFile(tempDir, "crafted-", ".xlsx");
        Files.write(file, rewritten.toByteArray());
        return file;
    }

    public static class BigRow {
        @ExcelColumn(name = "编号", index = 0)
        private String code;
        @ExcelColumn(name = "数量", index = 1)
        private BigInteger quantity;

        public BigRow() {
        }
    }
}
