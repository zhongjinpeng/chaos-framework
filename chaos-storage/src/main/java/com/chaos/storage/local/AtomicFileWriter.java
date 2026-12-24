package com.chaos.storage.local;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

/**
 * 先把内容写入暂存文件，全部写入成功后才以原子移动发布到目标文件名。
 *
 * @author Michael
 * @since 1.0.0
 */
final class AtomicFileWriter {

    /**
     * 暂存文件名格式。旧版本把暂存文件放在目标目录里，进程崩溃后会残留，读取与列表一律不把它们当作对象。
     */
    static final Pattern TEMPORARY_NAME = Pattern.compile("\\.upload-.*\\.tmp");

    private AtomicFileWriter() {
    }

    /**
     * 在目标文件所在目录暂存后发布。
     *
     * @param target 调用方已校验目录归属、分配唯一文件名的目标路径
     * @param content 从当前位置复制到流结束，流由调用方关闭
     * @throws IOException 创建、复制或移动失败；清理暂存文件的次要异常附在原始异常上
     */
    static void write(Path target, InputStream content) throws IOException {
        write(target, content, target.toAbsolutePath().getParent());
    }

    /**
     * 创建所需目录，将内容复制到暂存目录中的临时文件，再以原子移动发布；不支持原子移动时写入失败。
     *
     * @param target 调用方已校验目录归属、分配唯一文件名的目标路径
     * @param content 从当前位置复制到流结束，流由调用方关闭
     * @param stagingDirectory 暂存目录，必须与目标位于同一文件系统
     * @throws IOException 创建、复制或移动失败；清理暂存文件的次要异常附在原始异常上
     */
    static void write(Path target, InputStream content, Path stagingDirectory) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Files.createDirectories(stagingDirectory);
        Path temporary = Files.createTempFile(stagingDirectory, ".upload-", ".tmp");
        try {
            Files.copy(content, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException | SecurityException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /**
     * 文件名是否为暂存文件。
     */
    static boolean isTemporary(Path file) {
        Path name = file.getFileName();
        return name != null && TEMPORARY_NAME.matcher(name.toString()).matches();
    }
}
