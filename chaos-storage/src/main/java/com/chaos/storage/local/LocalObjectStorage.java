package com.chaos.storage.local;

import com.chaos.core.digest.Sha256;
import com.chaos.storage.CountingInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 服务端分配键的本地对象存储；统一路径边界、原子写入和流式摘要，不承担业务授权。
 *
 * <p>写入先落到根目录下的暂存目录 {@value #STAGING_DIRECTORY}，完整写入后才原子移动到目标位置，
 * 进程崩溃留下的暂存文件不会出现在对象目录里。以 {@code .chaos-} 开头的顶层目录由存储自身使用，
 * 文件名形如 {@code .upload-*.tmp} 的是暂存文件，两者都不能作为对象键读写。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class LocalObjectStorage {

    /**
     * 根目录下的暂存目录名。
     */
    static final String STAGING_DIRECTORY = ".chaos-tmp";

    /**
     * 存储自身使用的顶层目录前缀。
     */
    static final String RESERVED_PREFIX = ".chaos-";

    private final Path root;

    private final Pattern allowedKeys;

    /**
     * 创建存储适配器，存储根目录及允许的键格式由业务适配器固定配置。
     *
     * @param root 可信本地根目录，可尚不存在
     * @param allowedKeys 业务允许的完整相对键格式，不能来自 HTTP 参数
     */
    public LocalObjectStorage(Path root, Pattern allowedKeys) {
        this.root = root.toAbsolutePath().normalize();
        this.allowedKeys = Objects.requireNonNull(allowedKeys);
    }

    /**
     * 以流式方式原子写入并返回实际大小和摘要，失败清理临时文件。
     *
     * @param key 已由服务端生成并符合本存储格式的相对键
     * @param content 从当前位置读取，调用方负责关闭
     * @return 持久化字节的大小与 SHA-256
     * @throws IOException 文件写入失败时抛出
     */
    public StoredObject write(String key, InputStream content) throws IOException {
        return writeTo(resolve(key), content);
    }

    /**
     * 打开已授权的内部对象。
     *
     * @param key 由业务数据库取得并经过归属校验的相对键
     * @return 调用方负责关闭的读取流
     * @throws IOException 对象不存在或无法读取时抛出
     */
    public InputStream open(String key) throws IOException {
        return Files.newInputStream(resolve(key));
    }

    /**
     * 删除已授权对象；对象不存在时幂等成功。
     *
     * @param key 业务已确认不再使用或需要回滚清理的相对键
     * @throws IOException 删除失败时抛出
     */
    public void delete(String key) throws IOException {
        Files.deleteIfExists(resolve(key));
    }

    /**
     * 对象是否存在（普通文件）。
     *
     * @param key 符合本存储格式的相对键
     * @return 存在返回 {@code true}
     * @since 4.4.0
     */
    public boolean exists(String key) {
        return Files.isRegularFile(resolve(key));
    }

    /**
     * 清理进程崩溃后残留的暂存文件：暂存目录里的，以及旧版本留在对象目录里的 {@code .upload-*.tmp}。
     *
     * <p>只删除最后修改时间早于 {@code olderThan} 的文件，避免误删正在写入的上传。</p>
     *
     * @param olderThan 残留判定时长，必须为正
     * @return 删除的文件数
     * @throws IOException 遍历存储目录失败时抛出；单个文件删除失败会被跳过
     * @since 4.4.0
     */
    public int purgeStaleTemporaryFiles(Duration olderThan) throws IOException {
        if (olderThan == null || olderThan.isNegative() || olderThan.isZero()) {
            throw new IllegalArgumentException("olderThan must be positive");
        }
        if (!Files.isDirectory(root)) {
            return 0;
        }
        Instant cutoff = Instant.now().minus(olderThan);
        int[] deleted = {0};
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && AtomicFileWriter.isTemporary(file)
                        && attributes.lastModifiedTime().toInstant().isBefore(cutoff)) {
                    try {
                        if (Files.deleteIfExists(file)) {
                            deleted[0]++;
                        }
                    } catch (IOException | SecurityException ignored) {
                        // 删除失败留给下一轮
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure) {
                return FileVisitResult.CONTINUE;
            }
        });
        return deleted[0];
    }

    /**
     * 存储根目录。
     */
    Path root() {
        return root;
    }

    /**
     * 原子写入已解析的路径并返回实际大小和摘要。
     */
    StoredObject writeTo(Path target, InputStream content) throws IOException {
        MessageDigest digest = Sha256.newDigest();
        CountingInputStream input = new CountingInputStream(new DigestInputStream(content, digest));
        AtomicFileWriter.write(target, input, root.resolve(STAGING_DIRECTORY));
        return new StoredObject(input.count(), HexFormat.of().formatHex(digest.digest()));
    }

    /**
     * 解析对象键：必须匹配业务键格式，且不能落在存储保留的目录或暂存文件名上。
     */
    Path resolve(String key) {
        if (key == null || !allowedKeys.matcher(key).matches()) {
            throw new IllegalArgumentException("文件存储键不合法");
        }
        Path file = resolveInternal(key);
        if (root.relativize(file).getName(0).toString().startsWith(RESERVED_PREFIX)
                || AtomicFileWriter.isTemporary(file)) {
            throw new IllegalArgumentException("文件存储键不合法");
        }
        return file;
    }

    /**
     * 解析根目录内的相对路径，只校验目录边界和符号链接，供存储自身的保留目录使用。
     */
    Path resolveInternal(String relative) {
        Path file = root.resolve(relative).normalize();
        if (!file.startsWith(root) || file.equals(root)) {
            throw new IllegalArgumentException("文件超出存储目录");
        }
        // 根目录的宿主挂载可使用符号链接；根目录内不接受链接跳转。
        for (Path current = file;
                current != null && !current.equals(root);
                current = current.getParent()) {
            if (Files.isSymbolicLink(current)) {
                throw new IllegalArgumentException("存储目录内不允许符号链接");
            }
        }
        return file;
    }

    /**
     * 打开已解析路径上的普通文件；路径不存在或不是普通文件时按不存在处理。
     */
    static InputStream openRegular(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new NoSuchFileException(file.toString());
        }
        return Files.newInputStream(file);
    }

    /**
     * 已写入对象的可信摘要。
     *
     * @param size 实际写入字节数
     * @param sha256 小写 SHA-256
     */
    public record StoredObject(long size, String sha256) {
    }
}
