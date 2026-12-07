package com.chaos.core.io;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 有界 ZIP 归档安全扫描工具（供文件类型嗅探与电子表格导入共享使用）。
 *
 * <p>流式读取并丢弃条目字节以统计真实解压体积，防止 ZIP 炸弹（高压缩比或超多条目）耗尽内存或磁盘；
 * 当条目未在本地头写入压缩体积（{@code compressedSize <= 0}）时，自动回退使用物理归档文件大小计算压缩比。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ZipArchives {
    private ZipArchives() {}

    /**
     * 单个 ZIP 归档的资源上限配置（不修改任何 JVM 全局 ZIP 静态配置）。
     *
     * @param maxUncompressedBytes 允许的最大累计解压字节数
     * @param maxEntries 允许的最大条目总数（含目录）
     * @param maxCompressionRatio 允许的最大解压/压缩体积比
     */
    public record Limits(long maxUncompressedBytes, int maxEntries, int maxCompressionRatio) {
        public Limits {
            if (maxUncompressedBytes < 1 || maxEntries < 1 || maxCompressionRatio < 1) {
                throw new IllegalArgumentException("ZIP limits must be positive");
            }
        }
    }

    /**
     * 通过受控临时文件扫描内存中的 ZIP 字节数组，无论成功或失败均确保删除临时文件。
     *
     * @param content 已受上层上传大小限制约束的压缩字节数组
     * @param limits 解压体积、条目数与压缩比限制
     * @return 不可变的条目名称集合
     * @throws IOException 当 ZIP 损坏或超出安全阈值时抛出
     */
    public static Set<String> inspect(byte[] content, Limits limits) throws IOException {
        Path staged = Files.createTempFile("chaos-archive-", ".zip");
        Set<String> names;
        try {
            Files.write(staged, content);
            names = inspect(staged, limits);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException | SecurityException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        Files.deleteIfExists(staged);
        return names;
    }

    /**
     * Scans a staged archive, closing the internally opened file stream.
     * @param path caller-owned staged file, never deleted by this method
     * @param limits expansion and entry limits
     * @return immutable set of entry names
     * @throws IOException when the file is unreadable, corrupt or exceeds limits
     */
    public static Set<String> inspect(Path path, Limits limits) throws IOException {
        // ZipFile also validates the central directory of staged files before parsing.
        try (var zip = new ZipFile(path.toFile(), java.nio.charset.StandardCharsets.UTF_8)) {
            if (zip.size() > limits.maxEntries()) {
                throw new IOException("ZIP archive contains too many entries");
            }
            Set<String> names = new HashSet<>();
            byte[] buffer = new byte[16 * 1024];
            long expanded = 0;
            long compressed = 0;
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                names.add(entry.getName());
                try (var input = zip.getInputStream(entry)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (read > limits.maxUncompressedBytes() - expanded) {
                            throw new IOException("ZIP archive expands beyond limit");
                        }
                        expanded += read;
                    }
                }
                compressed += Math.max(0, entry.getCompressedSize());
            }
            long effectiveCompressed = compressed > 0 ? compressed : Math.max(1L, Files.size(path));
            if ((double) expanded / effectiveCompressed > limits.maxCompressionRatio()) {
                throw new IOException("ZIP compression ratio exceeds limit");
            }
            return Set.copyOf(names);
        }
    }
}
