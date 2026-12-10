package com.chaos.excel.error;

import com.chaos.excel.ExcelDocument;
import com.chaos.excel.ExcelFile;
import com.chaos.excel.ExcelProcessingException;
import com.chaos.core.importing.ImportRowError;
import com.chaos.excel.importer.ImportResult;
import com.chaos.excel.internal.FileNames;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * 将导入错误渲染为可直接下载的 XLSX 文件。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ImportErrorReport {

    private static final int MAX_WIDTH = 255;

    private ImportErrorReport() {
    }

    /**
     * 创建错误文件。
     *
     * @param result 导入结果
     * @return 没有错误时返回空
     */
    public static Optional<ExcelFile> create(ImportResult result) {
        if (result.errors().isEmpty()) {
            return Optional.empty();
        }
        try (XSSFWorkbook workbook = new XSSFWorkbook();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Styles styles = new Styles(workbook);
            Map<String, List<ImportRowError>> bySheet = groupBySheet(result.errors());
            Set<String> sheetNames = new LinkedHashSet<>();
            for (Map.Entry<String, List<ImportRowError>> entry : bySheet.entrySet()) {
                writeSheet(workbook, styles, entry.getKey(), entry.getValue(),
                        result.sheetHeaders().getOrDefault(entry.getKey(), List.of()), sheetNames);
            }
            workbook.write(output);
            String filename = FileNames.timestamped(
                    FileNames.baseName(result.originalFilename()), "-导入错误");
            return Optional.of(ExcelDocument.xlsx(filename, output.toByteArray()));
        } catch (IOException exception) {
            throw new ExcelProcessingException("Excel error report creation failed", exception);
        }
    }

    private static Map<String, List<ImportRowError>> groupBySheet(List<ImportRowError> errors) {
        Map<String, List<ImportRowError>> grouped = new LinkedHashMap<>();
        for (ImportRowError error : errors) {
            grouped.computeIfAbsent(error.sheetName(), key -> new ArrayList<>()).add(error);
        }
        return grouped;
    }

    private static void writeSheet(
            XSSFWorkbook workbook,
            Styles styles,
            String sourceSheet,
            List<ImportRowError> errors,
            List<String> headers,
            Set<String> sheetNames) {
        String sheetName = FileNames.sheetName("错误-" + sourceSheet, sheetNames);
        sheetNames.add(sheetName);
        Sheet sheet = workbook.createSheet(sheetName);
        int columnCount = 2 + headers.size() + 3;
        Row header = sheet.createRow(0);
        int column = 0;
        writeHeader(header, column++, "行号", styles);
        writeHeader(header, column++, "工作表", styles);
        for (String name : headers) {
            writeHeader(header, column++, name, styles);
        }
        writeHeader(header, column++, "错误字段", styles);
        writeHeader(header, column++, "错误原因", styles);
        writeHeader(header, column, "错误码", styles);
        int rowIndex = 1;
        for (ImportRowError error : errors) {
            Row row = sheet.createRow(rowIndex++);
            int cell = 0;
            row.createCell(cell++).setCellValue(error.rowNumber());
            row.createCell(cell++).setCellValue(sourceSheet);
            for (int index = 0; index < headers.size(); index++) {
                writeText(row.createCell(cell++), error.rawCells().getOrDefault(index, ""),
                        styles.body, styles.bodyQuotePrefixed);
            }
            writeText(row.createCell(cell++), error.columnName(), styles.body, styles.bodyQuotePrefixed);
            writeText(row.createCell(cell++), error.message(), styles.error, styles.errorQuotePrefixed);
            Cell code = row.createCell(cell);
            code.setCellValue(error.code());
            code.setCellStyle(styles.body);
        }
        sheet.createFreezePane(0, 1);
        for (int index = 0; index < columnCount; index++) {
            int width = switch (index) {
                case 0 -> 8;
                case 1 -> 12;
                case 2 -> 20;
                default -> 18;
            };
            if (index == columnCount - 2) {
                width = 40;
            }
            sheet.setColumnWidth(index, Math.min(width, MAX_WIDTH) * 256);
        }
        header.setHeightInPoints(30);
    }

    /**
     * XLSX 单元格文本上限（32767 字符）。
     */
    private static final int MAX_TEXT_LENGTH = SpreadsheetVersion.EXCEL2007.getMaxTextLength();

    private static final String TRUNCATED_MARK = "…(truncated)";

    private static void writeHeader(Row row, int column, String value, Styles styles) {
        writeText(row.createCell(column), value, styles.header, styles.headerQuotePrefixed);
    }

    /**
     * 写入未受信任文本：值原样保存；以公式控制符开头时改用引号前缀样式，阻断电子表格公式注入（Formula Injection / DDE）。
     */
    private static void writeText(Cell cell, String value, CellStyle plain, CellStyle quotePrefixed) {
        String text = value == null ? "" : value;
        if (text.length() > MAX_TEXT_LENGTH) {
            // 错误报告不能因为某个原始值或错误信息过长而整体生成失败：截断到 XLSX 单元格上限并标注。
            text = text.substring(0, MAX_TEXT_LENGTH - TRUNCATED_MARK.length()) + TRUNCATED_MARK;
        }
        cell.setCellValue(text);
        cell.setCellStyle(isFormulaLike(text) ? quotePrefixed : plain);
    }

    /**
     * 判断文本是否以公式控制符（{@code = + - @ \t \r}）开头。
     *
     * <p>不再在值前追加单引号：单引号会成为单元格数据的一部分，用户修正后重新导入时数据被篡改。</p>
     */
    static boolean isFormulaLike(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r';
    }

    private static final class Styles {
        private final CellStyle header;
        private final CellStyle body;
        private final CellStyle error;
        private final CellStyle headerQuotePrefixed;
        private final CellStyle bodyQuotePrefixed;
        private final CellStyle errorQuotePrefixed;

        private Styles(XSSFWorkbook workbook) {
            this.header = headerStyle(workbook);
            this.body = bodyStyle(workbook);
            this.error = workbook.createCellStyle();
            this.error.cloneStyleFrom(body);
            Font font = workbook.createFont();
            font.setColor(IndexedColors.RED.getIndex());
            this.error.setFont(font);
            this.headerQuotePrefixed = quotePrefixed(workbook, header);
            this.bodyQuotePrefixed = quotePrefixed(workbook, body);
            this.errorQuotePrefixed = quotePrefixed(workbook, error);
        }

        private static CellStyle quotePrefixed(XSSFWorkbook workbook, CellStyle base) {
            CellStyle style = workbook.createCellStyle();
            style.cloneStyleFrom(base);
            style.setQuotePrefixed(true);
            return style;
        }

        private static CellStyle headerStyle(XSSFWorkbook workbook) {
            Font font = workbook.createFont();
            font.setBold(true);
            CellStyle style = workbook.createCellStyle();
            style.setFont(font);
            style.setFillForegroundColor(IndexedColors.ROSE.getIndex());
            style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            style.setAlignment(HorizontalAlignment.CENTER);
            style.setVerticalAlignment(VerticalAlignment.CENTER);
            borders(style);
            return style;
        }

        private static CellStyle bodyStyle(XSSFWorkbook workbook) {
            CellStyle style = workbook.createCellStyle();
            style.setAlignment(HorizontalAlignment.CENTER);
            style.setVerticalAlignment(VerticalAlignment.CENTER);
            borders(style);
            return style;
        }

        private static void borders(CellStyle style) {
            style.setBorderTop(BorderStyle.THIN);
            style.setBorderRight(BorderStyle.THIN);
            style.setBorderBottom(BorderStyle.THIN);
            style.setBorderLeft(BorderStyle.THIN);
        }
    }
}
