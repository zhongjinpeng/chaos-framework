package com.chaos.excel.document;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chaos.core.io.ZipArchives;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

class OfficeDocumentsTest {

    private static final ZipArchives.Limits LIMITS =
            new ZipArchives.Limits(256L * 1024 * 1024, 10000, 1000);

    @Test
    void acceptsWordAndExcelAndRejectsMismatchedContainers() throws Exception {
        var output = new ByteArrayOutputStream();
        try (var word = new XWPFDocument()) {
            word.createParagraph().createRun().setText("Synthetic document");
            word.write(output);
        }
        byte[] docx = output.toByteArray();
        OfficeDocuments.validate(docx, OfficeDocuments.Format.DOCX, LIMITS);
        assertTrue(FileSignatures.matches("docx", docx, LIMITS));
        assertFalse(FileSignatures.matches("xlsx", docx, LIMITS));
        assertThrows(
                OfficeDocuments.Rejected.class,
                () -> OfficeDocuments.validate(docx, OfficeDocuments.Format.XLSX, LIMITS));
        assertThrows(
                OfficeDocuments.Rejected.class,
                () -> OfficeDocuments.validate(
                        docx,
                        OfficeDocuments.Format.DOCX,
                        new ZipArchives.Limits(1, 100, 1000)));
        output.reset();
        try (var workbook = new XSSFWorkbook()) {
            workbook.createSheet("Synthetic");
            workbook.write(output);
        }
        OfficeDocuments.validate(output.toByteArray(), OfficeDocuments.Format.XLSX, LIMITS);
        output.reset();
        try (var workbook = new HSSFWorkbook()) {
            workbook.createSheet("Synthetic");
            workbook.write(output);
        }
        OfficeDocuments.validate(output.toByteArray(), OfficeDocuments.Format.XLS, LIMITS);
    }

    @Test
    void strictInspectionRejectsMacrosAndEncryptionWithoutChangingSignaturePolicy() throws Exception {
        for (String entry : new String[] {"EncryptedPackage", "VBA"}) {
            var output = new ByteArrayOutputStream();
            try (var fs = new POIFSFileSystem()) {
                fs.getRoot().createDocument("WordDocument", new ByteArrayInputStream(new byte[] {1}));
                if (entry.equals("VBA")) {
                    fs.getRoot().createDirectory(entry);
                } else {
                    fs.getRoot().createDocument(entry, new ByteArrayInputStream(new byte[] {1}));
                }
                fs.writeFilesystem(output);
            }
            byte[] bytes = output.toByteArray();
            assertTrue(FileSignatures.matches("doc", bytes, LIMITS));
            var rejection = assertThrows(
                    OfficeDocuments.Rejected.class,
                    () -> OfficeDocuments.validate(bytes, OfficeDocuments.Format.DOC, LIMITS));
            assertEquals(
                    entry.equals("VBA") ? OfficeDocuments.Reason.MACROS : OfficeDocuments.Reason.ENCRYPTED,
                    rejection.reason());
        }
    }

    /**
     * 构造本地文件头视图与中央目录视图不一致的文件：前半段是无宏的工作簿（流式读取只看到它），
     * 后半段是启用宏的工作簿（中央目录指向它，下游按文件解析时实际使用）。宏检测必须基于与安全扫描相同的中央目录视图。
     */
    @Test
    void rejectsWorkbookWhoseLocalHeadersHideMacroEnabledCentralDirectory() throws Exception {
        byte[] benign = xlsx(false);
        byte[] macroEnabled = xlsx(true);
        var rejection = assertThrows(
                OfficeDocuments.Rejected.class,
                () -> OfficeDocuments.validate(macroEnabled, OfficeDocuments.Format.XLSX, LIMITS));
        assertEquals(OfficeDocuments.Reason.MACROS, rejection.reason());

        var crafted = new ByteArrayOutputStream();
        crafted.write(benign);
        crafted.write(macroEnabled);
        byte[] bytes = crafted.toByteArray();
        // 中央目录视图（java.util.zip）只能看到启用宏的工作簿。
        assertTrue(ZipArchives.inspect(bytes, LIMITS).contains("[Content_Types].xml"));
        // 按本地文件头流式解析只能看到无宏的前半段，这正是原实现的绕过路径。
        var streamed = org.apache.poi.openxml4j.opc.OPCPackage.open(new ByteArrayInputStream(bytes));
        try {
            assertFalse(streamed.getParts().stream()
                    .anyMatch(part -> part.getContentType().contains("macroEnabled")));
        } finally {
            streamed.revert();
        }

        var smuggled = assertThrows(
                OfficeDocuments.Rejected.class,
                () -> OfficeDocuments.validate(bytes, OfficeDocuments.Format.XLSX, LIMITS));
        assertEquals(OfficeDocuments.Reason.MACROS, smuggled.reason());
    }

    private static byte[] xlsx(boolean macroEnabled) throws Exception {
        var plain = new ByteArrayOutputStream();
        try (var workbook = new XSSFWorkbook()) {
            workbook.createSheet("Synthetic");
            workbook.write(plain);
        }
        if (!macroEnabled) {
            return plain.toByteArray();
        }
        var rewritten = new ByteArrayOutputStream();
        try (var in = new java.util.zip.ZipInputStream(new ByteArrayInputStream(plain.toByteArray()));
                var out = new java.util.zip.ZipOutputStream(rewritten)) {
            java.util.zip.ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                byte[] data = in.readAllBytes();
                if (entry.getName().equals("[Content_Types].xml")) {
                    data = new String(data, java.nio.charset.StandardCharsets.UTF_8)
                            .replace("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml",
                                    "application/vnd.ms-excel.sheet.macroEnabled.main+xml")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
                out.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                out.write(data);
                out.closeEntry();
            }
        }
        return rewritten.toByteArray();
    }
}
