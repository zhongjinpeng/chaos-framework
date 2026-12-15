package com.chaos.excel.internal.poi;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 读取暂存的 xlsx 不能改写文件本身：否则记录的大小、摘要会和磁盘内容对不上，并发读取还可能读到写了一半的内容。
 */
class ReadOnlyPackageTest {

    @TempDir
    Path tempDir;

    @Test
    void readingWorkbookShouldNotRewriteTheStagedFile() throws Exception {
        Path file = tempDir.resolve("staged.xlsx");
        Files.write(file, uncompressed(workbookBytes()));
        byte[] before = Files.readAllBytes(file);

        assertThat(PoiWorkbookInspector.sheetNames(file)).containsExactly("Data");
        List<Integer> rows = new ArrayList<>();
        PoiSheetReader.read(file, "Data", 1, 100, 10, (rowNumber, cells) -> rows.add(rowNumber));

        assertThat(rows).containsExactly(2);
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
    }

    private static byte[] workbookBytes() throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = workbook.createSheet("Data");
            sheet.createRow(0).createCell(0).setCellValue("name");
            sheet.createRow(1).createCell(0).setCellValue("alice");
            workbook.write(out);
            return out.toByteArray();
        }
    }

    /**
     * 用压缩级别 0 重新打包：POI 回写时会按自己的默认级别重新压缩，文件内容一定会变。
     */
    private static byte[] uncompressed(byte[] xlsx) throws Exception {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new java.io.ByteArrayInputStream(xlsx));
                ZipOutputStream out = new ZipOutputStream(result)) {
            out.setLevel(0);
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                out.putNextEntry(new ZipEntry(entry.getName()));
                in.transferTo((OutputStream) out);
                out.closeEntry();
            }
        }
        return result.toByteArray();
    }
}
