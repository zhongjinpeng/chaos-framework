package com.chaos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.storage.local.LocalObjectStorageClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 策略装饰器对 4.4.0 新增写入口（元数据上传、复制、分片、预签名 PUT）的约束测试。
 */
class PolicyEnforcingObjectStorageClientTest {

    private static final String BUCKET = "files";

    @TempDir
    Path root;

    private LocalObjectStorageClient backend;

    private PolicyEnforcingObjectStorageClient guarded;

    @BeforeEach
    void setUp() {
        backend = new LocalObjectStorageClient(root);
        guarded = new PolicyEnforcingObjectStorageClient(backend,
                new StoragePolicy(16, Set.of("text/plain", "application/octet-stream"), true, true));
    }

    /**
     * 读操作原样委托；带元数据的上传同样经过类型、大小和嗅探校验，嗅探读过的文件头不会丢。
     */
    @Test
    void shouldDelegateReadsAndCheckMetadataUploads() throws IOException {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);

        assertThat(guarded.put(BUCKET, "a.txt", new ByteArrayInputStream(content), -1, "text/plain", Map.of("k", "v"))
                .size()).isEqualTo(5);

        try (InputStream in = guarded.get(BUCKET, "a.txt")) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        assertThat(guarded.stat(BUCKET, "a.txt").userMetadata()).containsEntry("k", "v");
        assertThat(guarded.exists(BUCKET, "a.txt")).isTrue();
        assertThat(guarded.list(BUCKET, null, null, 10).objects()).hasSize(1);
        assertThatThrownBy(() -> guarded.put(BUCKET, "b.html", new ByteArrayInputStream(content), 5, "text/html",
                Map.of())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("contentType");
        assertThatThrownBy(() -> guarded.put(BUCKET, "c.txt", new ByteArrayInputStream(new byte[17]), 17,
                "text/plain", Map.of())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exceeds");
        guarded.delete(BUCKET, "a.txt");
        assertThat(guarded.exists(BUCKET, "a.txt")).isFalse();
    }

    /**
     * 回归：无类型对象复制成 .html 会让存储按扩展名推断出可执行类型；超出当前大小上限的对象也不能复制。
     */
    @Test
    void copyShouldApplyPolicyToTargetKeyAndSize() {
        backend.put(BUCKET, "raw", new ByteArrayInputStream(new byte[] {1}), 1, null);
        backend.put(BUCKET, "huge.bin", new ByteArrayInputStream(new byte[32]), 32, "application/octet-stream");

        // 白名单为空时普通类型不受限，但无类型对象的目标扩展名仍按可执行类型推断
        PolicyEnforcingObjectStorageClient open = new PolicyEnforcingObjectStorageClient(backend,
                new StoragePolicy(16, Set.of()));
        assertThat(open.copy(BUCKET, "raw", BUCKET, "raw-copy").size()).isEqualTo(1);
        assertThatThrownBy(() -> open.copy(BUCKET, "raw", BUCKET, "page.html"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("contentType");
        // 配置了白名单时，没有记录类型的对象不能复制
        assertThatThrownBy(() -> guarded.copy(BUCKET, "raw", BUCKET, "raw-copy-2"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("contentType");
        assertThatThrownBy(() -> guarded.copy(BUCKET, "huge.bin", BUCKET, "huge-copy.bin"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exceeds");
        assertThat(backend.exists(BUCKET, "page.html")).isFalse();
        assertThat(backend.exists(BUCKET, "huge-copy.bin")).isFalse();
    }

    /**
     * 分片上传：声明类型不允许时不能开始；单片超限立即拒绝；各片合计超限时放弃上传；合并后超限则删除对象。
     */
    @Test
    void multipartShouldEnforceTypeAndTotalSize() {
        assertThatThrownBy(() -> guarded.initiateMultipartUpload(BUCKET, "a.svg", "image/svg+xml"))
                .isInstanceOf(IllegalArgumentException.class);

        String uploadId = guarded.initiateMultipartUpload(BUCKET, "big.bin", "application/octet-stream");
        assertThatThrownBy(() -> guarded.uploadPart(BUCKET, "big.bin", uploadId, 1,
                new ByteArrayInputStream(new byte[17]), 17)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guarded.uploadPart(BUCKET, "big.bin", uploadId, 1,
                new ByteArrayInputStream(new byte[17]), -1)).isInstanceOf(IllegalArgumentException.class);
        UploadedPart first = guarded.uploadPart(BUCKET, "big.bin", uploadId, 1,
                new ByteArrayInputStream(new byte[10]), 10);
        UploadedPart second = guarded.uploadPart(BUCKET, "big.bin", uploadId, 2,
                new ByteArrayInputStream(new byte[10]), -1);

        assertThatThrownBy(() -> guarded.completeMultipartUpload(BUCKET, "big.bin", uploadId, List.of(first, second)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exceeds");
        assertThat(backend.exists(BUCKET, "big.bin")).isFalse();
        // 合计超限时上传已被放弃
        assertThatThrownBy(() -> backend.uploadPart(BUCKET, "big.bin", uploadId, 3,
                new ByteArrayInputStream(new byte[1]), 1))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());

        // 调用方谎报分片大小：合并后按实际字节数复核
        String lying = guarded.initiateMultipartUpload(BUCKET, "lying.bin", "application/octet-stream");
        UploadedPart a = guarded.uploadPart(BUCKET, "lying.bin", lying, 1, new ByteArrayInputStream(new byte[10]), 10);
        UploadedPart b = guarded.uploadPart(BUCKET, "lying.bin", lying, 2, new ByteArrayInputStream(new byte[10]), 10);
        assertThatThrownBy(() -> guarded.completeMultipartUpload(BUCKET, "lying.bin", lying,
                List.of(new UploadedPart(1, a.etag(), 1), new UploadedPart(2, b.etag(), 1))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exceeds");
        assertThat(backend.exists(BUCKET, "lying.bin")).isFalse();

        String ok = guarded.initiateMultipartUpload(BUCKET, "ok.bin", "application/octet-stream");
        UploadedPart only = guarded.uploadPart(BUCKET, "ok.bin", ok, 1, new ByteArrayInputStream(new byte[4]), 4);
        assertThat(guarded.completeMultipartUpload(BUCKET, "ok.bin", ok, List.of(only)).size()).isEqualTo(4);
        guarded.abortMultipartUpload(BUCKET, "ok.bin", ok);
    }

    /**
     * 预签名：GET 原样委托；PUT 需要策略允许且声明类型在白名单内，之后才轮到后端决定是否支持。
     */
    @Test
    void presignedPutShouldRequirePolicyOptInAndAllowedType() {
        assertThatThrownBy(() -> guarded.presignedGetUrl(BUCKET, "a.txt", Duration.ofMinutes(1)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> guarded.presignedPutUrl(BUCKET, "a.html", Duration.ofMinutes(1), "text/html"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("contentType");
        assertThatThrownBy(() -> guarded.presignedPutUrl(BUCKET, "a.txt", Duration.ofMinutes(1), "text/plain"))
                .isInstanceOf(UnsupportedOperationException.class);

        PolicyEnforcingObjectStorageClient closed = new PolicyEnforcingObjectStorageClient(backend,
                new StoragePolicy(16, Set.of("text/plain")));
        assertThatThrownBy(() -> closed.presignedPutUrl(BUCKET, "a.txt", Duration.ofMinutes(1), "text/plain"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("presigned PUT");
        assertThat(new PolicyEnforcingObjectStorageClient(backend, null).policy().allowPresignedPut()).isTrue();
    }
}
