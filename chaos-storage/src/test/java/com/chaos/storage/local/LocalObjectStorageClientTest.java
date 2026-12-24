package com.chaos.storage.local;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.storage.ObjectStat;
import com.chaos.storage.ObjectStorageException;
import com.chaos.storage.UploadedPart;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 本地卷实现特有行为测试：元数据持久化、暂存文件隔离与残留清理。
 */
class LocalObjectStorageClientTest {

    @TempDir
    Path root;

    /**
     * 内容类型、摘要和用户元数据落盘，换一个客户端实例（进程重启）仍能读到；删除时一并清理。
     */
    @Test
    void shouldPersistContentTypeAndMetadataAcrossInstances() throws IOException {
        byte[] content = {1, 2, 3};
        new LocalObjectStorageClient(root).put("files", "a/b.bin", new ByteArrayInputStream(content), 3,
                "application/x-demo", Map.of("k", "v"));

        LocalObjectStorageClient reopened = new LocalObjectStorageClient(root);
        ObjectStat stat = reopened.stat("files", "a/b.bin");
        assertThat(stat.contentType()).isEqualTo("application/x-demo");
        assertThat(stat.etag()).isEqualTo(com.chaos.core.digest.Sha256.hex(content));
        assertThat(stat.userMetadata()).containsExactly(Map.entry("k", "v"));

        reopened.delete("files", "a/b.bin");
        try (Stream<Path> remaining = Files.walk(root)) {
            assertThat(remaining.filter(Files::isRegularFile)).isEmpty();
        }
    }

    /**
     * 写入失败不在对象目录留下任何文件：暂存文件位于根目录下的保留目录，并在失败时删除。
     */
    @Test
    void failedUploadShouldLeaveNothingInBucketDirectory() throws IOException {
        LocalObjectStorageClient client = new LocalObjectStorageClient(root);
        InputStream broken = new InputStream() {
            private int count;

            @Override
            public int read() throws IOException {
                if (count++ > 3) {
                    throw new IOException("client aborted");
                }
                return 'x';
            }
        };

        assertThatThrownBy(() -> client.put("files", "a.bin", broken, -1, "text/plain"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        ex -> assertThat(ex.category()).isEqualTo(ObjectStorageException.Category.UNKNOWN))
                .hasRootCauseMessage("client aborted");

        assertThat(client.exists("files", "a.bin")).isFalse();
        try (Stream<Path> remaining = Files.walk(root)) {
            assertThat(remaining.filter(Files::isRegularFile)).isEmpty();
        }
    }

    /**
     * 回归：旧版本崩溃后留在对象目录里的 .upload-*.tmp 能被当作合法对象读取和列出。
     */
    @Test
    void leftoverTemporaryFilesShouldNotBeReadableOrListed() throws IOException {
        LocalObjectStorageClient client = new LocalObjectStorageClient(root);
        client.put("files", "dir/real.txt", new ByteArrayInputStream(new byte[] {1}), 1, "text/plain");
        Path leftover = root.resolve("files/dir/.upload-123456.tmp");
        Files.write(leftover, new byte[] {9, 9});

        assertThatThrownBy(() -> client.get("files", "dir/.upload-123456.tmp"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.stat("files", "dir/.upload-123456.tmp"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.put("files", "dir/.upload-1.tmp", new ByteArrayInputStream(new byte[1]), 1,
                "text/plain")).isInstanceOf(IllegalArgumentException.class);
        assertThat(client.list("files", null, null, 10).objects())
                .extracting(ObjectStat::objectKey).containsExactly("dir/real.txt");
    }

    /**
     * 残留清理只删除超过时限的暂存文件和未完成的分片上传，不动正常对象和仍在进行的上传。
     */
    @Test
    void purgeShouldRemoveOnlyStaleTemporaryFilesAndUploads() throws IOException {
        LocalObjectStorageClient client = new LocalObjectStorageClient(root);
        client.put("files", "keep.txt", new ByteArrayInputStream(new byte[] {1}), 1, "text/plain");
        Path staleLegacy = root.resolve("files/.upload-old.tmp");
        Path staleStaged = root.resolve(".chaos-tmp/.upload-old.tmp");
        Path fresh = root.resolve(".chaos-tmp/.upload-new.tmp");
        Files.createDirectories(staleStaged.getParent());
        for (Path file : List.of(staleLegacy, staleStaged, fresh)) {
            Files.write(file, new byte[] {1});
        }
        FileTime old = FileTime.from(Instant.now().minus(Duration.ofDays(2)));
        Files.setLastModifiedTime(staleLegacy, old);
        Files.setLastModifiedTime(staleStaged, old);

        String staleUpload = client.initiateMultipartUpload("files", "big.bin", null);
        client.uploadPart("files", "big.bin", staleUpload, 1, new ByteArrayInputStream(new byte[] {1}), 1);
        Path staleUploadDirectory = root.resolve(".chaos-multipart").resolve(staleUpload);
        try (Stream<Path> files = Files.list(staleUploadDirectory)) {
            for (Path file : files.toList()) {
                Files.setLastModifiedTime(file, old);
            }
        }
        Files.setLastModifiedTime(staleUploadDirectory, old);
        String activeUpload = client.initiateMultipartUpload("files", "active.bin", null);
        UploadedPart activePart = client.uploadPart("files", "active.bin", activeUpload, 1,
                new ByteArrayInputStream(new byte[] {7}), 1);

        assertThat(client.purgeStaleUploads(Duration.ofHours(24))).isEqualTo(3);

        assertThat(staleLegacy).doesNotExist();
        assertThat(staleStaged).doesNotExist();
        assertThat(fresh).exists();
        assertThat(staleUploadDirectory).doesNotExist();
        assertThat(client.exists("files", "keep.txt")).isTrue();
        assertThat(client.completeMultipartUpload("files", "active.bin", activeUpload, List.of(activePart)).size())
                .isEqualTo(1);
        assertThat(client.purgeStaleUploads(Duration.ofHours(24))).isZero();
        assertThatThrownBy(() -> client.purgeStaleUploads(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 存储保留目录不能作为对象键，直接使用 LocalObjectStorage 的业务适配器同样受保护。
     */
    @Test
    void reservedDirectoriesShouldNotBeAddressableAsObjects() throws IOException {
        LocalObjectStorage storage = new LocalObjectStorage(root, Pattern.compile(".+"));
        storage.write("tenant/a.bin", new ByteArrayInputStream(new byte[] {1}));

        assertThat(storage.exists("tenant/a.bin")).isTrue();
        assertThat(storage.exists("tenant/missing.bin")).isFalse();
        assertThatThrownBy(() -> storage.open(".chaos-tmp/x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.write(".chaos-meta/x", new ByteArrayInputStream(new byte[1])))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.open("tenant/.upload-1.tmp")).isInstanceOf(IllegalArgumentException.class);
        assertThat(storage.purgeStaleTemporaryFiles(Duration.ofMinutes(1))).isZero();
    }

    /**
     * 目录不是对象：读取与查询按不存在处理。
     */
    @Test
    void directoriesShouldNotBeTreatedAsObjects() {
        LocalObjectStorageClient client = new LocalObjectStorageClient(root);
        client.put("files", "dir/a.txt", new ByteArrayInputStream(new byte[] {1}), 1, "text/plain");

        assertThat(client.exists("files", "dir")).isFalse();
        assertThatThrownBy(() -> client.get("files", "dir"))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());
        assertThatThrownBy(() -> client.stat("files", "dir"))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());
    }
}
