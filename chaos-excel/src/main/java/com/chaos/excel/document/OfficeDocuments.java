package com.chaos.excel.document;

import com.chaos.core.io.ZipArchives;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

/**
 * 校验上传后缀与 Office 容器内容一致，拒绝加密和宏内容。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class OfficeDocuments {

    private OfficeDocuments() {
    }

    /** Supported Office formats, independent of application enums. */
    public enum Format {
        XLS,
        XLSX,
        DOC,
        DOCX
    }

    /** Stable technical rejection reasons for caller-owned business error mapping. */
    public enum Reason {
        INVALID,
        MISMATCH,
        ENCRYPTED,
        MACROS
    }

    /** Typed container rejection; contains no business error code. */
    public static final class Rejected extends IllegalArgumentException {

        private final Reason reason;

        private Rejected(Reason reason, String message, Throwable cause) {
            super(message, cause);
            this.reason = reason;
        }

        /** @return technical rejection reason */
        public Reason reason() {
            return reason;
        }
    }

    /**
     * 校验上传文件与声明的文档格式一致。
     *
     * @param content 原始文件内容
     * @param limits ZIP 解压资源上限，不修改 POI 全局配置
     * @param format 声明的 Office 文档格式
     */
    public static void validate(byte[] content, Format format, ZipArchives.Limits limits) {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(limits, "limits");
        if (content == null || content.length < 8) {
            invalid(Reason.INVALID, "文件为空或不是有效的 Office 文档");
        }

        boolean legacy = format == Format.XLS || format == Format.DOC;

        try {
            if (legacy) {
                if (FileMagic.valueOf(content) != FileMagic.OLE2) {
                    invalid(Reason.MISMATCH, "文件内容与后缀不匹配，请使用原格式文件");
                }

                try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(content))) {
                    DirectoryNode root = fs.getRoot();
                    if (root.hasEntry("EncryptedPackage") || root.hasEntry("EncryptionInfo")) {
                        invalid(Reason.ENCRYPTED, "不支持加密文档，请解除密码后上传");
                    }

                    if (hasMacros(root)) {
                        invalid(Reason.MACROS, "不支持包含宏的文档，请移除宏后上传");
                    }

                    if (format == Format.DOC && !root.hasEntry("WordDocument")
                            || format == Format.XLS
                                    && !root.hasEntry("Workbook")
                                    && !root.hasEntry("Book")) {
                        invalid(Reason.MISMATCH, "文件内容与 Excel / Word 后缀不匹配");
                    }
                }
            } else {
                if (FileMagic.valueOf(content) != FileMagic.OOXML) {
                    invalid(Reason.MISMATCH, "文件内容与后缀不匹配或已加密");
                }

                validateOpenXml(content, format, limits);
            }
        } catch (Rejected ex) {
            throw ex;
        } catch (Exception ex) {
            throw new Rejected(Reason.INVALID, "文档已损坏、加密或格式不受支持", ex);
        }
    }

    /**
     * 安全扫描与 POI 解析必须看到同一份条目视图。
     *
     * <p>{@link ZipArchives#inspect(Path, ZipArchives.Limits)} 按中央目录统计条目、解压体积和压缩比；
     * {@code OPCPackage.open(InputStream)} 却按本地文件头顺序读取，构造出只存在于本地头的条目即可绕过上限和宏检测。
     * 因此先落到受控临时文件，再以 {@link PackageAccess#READ} 打开（同样基于中央目录），
     * 关闭时调用 {@link OPCPackage#revert()} 避免回写文件。</p>
     */
    private static void validateOpenXml(byte[] content, Format format, ZipArchives.Limits limits)
            throws IOException, InvalidFormatException {
        Path staged = Files.createTempFile("chaos-office-", ".zip");
        try {
            Files.write(staged, content);
            ZipArchives.inspect(staged, limits);
            OPCPackage pkg = OPCPackage.open(staged.toFile(), PackageAccess.READ);
            try {
                String expected = format == Format.XLSX
                        ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"
                        : "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";
                boolean found = false;

                for (PackagePart part : pkg.getParts()) {
                    String type = part.getContentType().toLowerCase(Locale.ROOT);
                    if (type.contains("macroenabled") || type.contains("vbaproject")) {
                        invalid(Reason.MACROS, "不支持包含宏的文档");
                    }

                    if (part.getContentType().equals(expected)) {
                        found = true;
                    }
                }

                if (!found) {
                    invalid(Reason.MISMATCH, "文件内容与 Excel / Word 后缀不匹配");
                }
            } finally {
                pkg.revert();
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static boolean hasMacros(DirectoryEntry dir) throws IOException {
        for (Entry entry : dir) {
            String name = entry.getName().toLowerCase(Locale.ROOT);
            if (name.equals("vba") || name.equals("macros") || name.contains("_vba_project")) {
                return true;
            }

            if (entry instanceof DirectoryEntry child) {
                if (hasMacros(child)) {
                    return true;
                }
            }
        }

        return false;
    }

    private static void invalid(Reason reason, String message) {
        throw new Rejected(reason, message, null);
    }
}
