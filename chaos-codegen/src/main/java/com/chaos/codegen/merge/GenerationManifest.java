package com.chaos.codegen.merge;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;

/**
 * 代码生成清单：记录生成器上一次写入每个文件时的“骨架指纹”，用于识别手工修改。
 *
 * <p>设计目的：保护区合并只能保留 {@code @chaos-preserve} 标记内的代码，标记外的手工修改在重新生成时会丢失；
 * 不含标记的手写文件更会被整体替换。清单让生成器在写入前判断已有文件是否仍是“上次生成的样子”：</p>
 * <ul>
 *     <li>骨架指纹 = 剔除所有保护区内部代码后的文本 SHA-256，因此只在保护区内修改不会改变指纹；</li>
 *     <li>指纹一致：文件未被手工改动（或只改了保护区内部），可以安全合并更新；</li>
 *     <li>指纹不一致或无记录：文件含保护区外的手工修改，或不是生成器创建的，必须拒绝覆盖。</li>
 * </ul>
 *
 * <p>清单保存在输出目录下的 {@value #RELATIVE_PATH}，键为相对路径，按字典序写出以便纳入版本管理与代码评审。
 * 实例非线程安全，一次生成过程使用一个实例。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class GenerationManifest {

    /**
     * 清单文件相对输出目录的路径。
     */
    public static final String RELATIVE_PATH = ".chaos-codegen/checksums.properties";

    private final Path file;

    private final Map<String, String> fingerprints;

    private GenerationManifest(Path file, Map<String, String> fingerprints) {
        this.file = file;
        this.fingerprints = fingerprints;
    }

    /**
     * 从输出目录加载清单；清单不存在时返回空清单。
     *
     * @param outputDir 代码生成输出目录，不能为 {@code null}
     * @return 清单实例
     * @throws IllegalStateException 清单文件存在但无法读取时抛出
     */
    public static GenerationManifest load(Path outputDir) {
        Path file = outputDir.resolve(RELATIVE_PATH);
        Map<String, String> fingerprints = new TreeMap<>();
        if (Files.isRegularFile(file)) {
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to read code generation manifest " + file, ex);
            }
            properties.stringPropertyNames().forEach(key -> fingerprints.put(key, properties.getProperty(key)));
        }
        return new GenerationManifest(file, fingerprints);
    }

    /**
     * 判断已有文件是否可由生成器安全更新。
     *
     * <p>文件骨架指纹与清单记录一致时返回 {@code true}。无记录时，只有含保护区的文件被视为生成器产物
     * （兼容引入清单之前生成的文件），不含保护区的文件一律视为手工维护。</p>
     *
     * @param relativePath 文件相对输出目录的路径
     * @param existingContent 磁盘上的当前内容
     * @return 可以安全更新时返回 {@code true}；需要拒绝覆盖时返回 {@code false}
     */
    public boolean isSafeToUpdate(String relativePath, String existingContent) {
        Optional<String> recorded = Optional.ofNullable(fingerprints.get(relativePath));
        if (recorded.isEmpty()) {
            return PreserveRegionMerger.hasPreserveRegions(existingContent);
        }
        return recorded.get().equals(fingerprint(existingContent));
    }

    /**
     * 记录生成器写入的文件内容指纹。
     *
     * @param relativePath 文件相对输出目录的路径
     * @param writtenContent 实际写入磁盘的内容
     */
    public void record(String relativePath, String writtenContent) {
        fingerprints.put(relativePath, fingerprint(writtenContent));
    }

    /**
     * 把清单写回磁盘。
     *
     * @throws IllegalStateException 写入失败时抛出
     */
    public void save() {
        // 不使用 Properties.store：它会写入时间戳注释，每次生成都产生无意义的版本差异
        StringBuilder content = new StringBuilder("# chaos-codegen 生成指纹，用于识别手工修改，请勿手工编辑\n");
        fingerprints.forEach((path, hash) -> content.append(escapeKey(path)).append('=').append(hash).append('\n'));
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write code generation manifest " + file, ex);
        }
    }

    private static String escapeKey(String key) {
        StringBuilder escaped = new StringBuilder(key.length());
        for (char c : key.toCharArray()) {
            if (c == '\\' || c == ' ' || c == ':' || c == '=' || c == '#' || c == '!') {
                escaped.append('\\');
            }
            escaped.append(c);
        }
        return escaped.toString();
    }

    /**
     * 计算骨架指纹：剔除保护区内部代码后的文本 SHA-256。
     *
     * @param content 源码文本
     * @return 十六进制指纹
     */
    static String fingerprint(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(PreserveRegionMerger.stripRegionBodies(content).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }
}
