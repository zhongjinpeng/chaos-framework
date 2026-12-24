package com.chaos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 三个内置对象存储后端共用的契约测试：同一组用例分别跑在 Local、MinIO、OSS 实现上，保证行为一致。
 *
 * <p>MinIO 与 OSS 子类用内存替身代替厂商 SDK 客户端，验证的是适配器对端口约定的实现（实际字节数、统一异常、
 * 分页游标、分片合并等），不是厂商服务本身。</p>
 */
public abstract class ObjectStorageClientContractTest {

    /**
     * 契约测试使用的存储桶名，同时满足本地目录名与 S3 存储桶命名规则。
     */
    protected static final String BUCKET = "contract-bucket";

    /**
     * 被测对象存储客户端，每个用例使用全新的空存储。
     *
     * @return 被测客户端
     */
    protected abstract ObjectStorageClient client();

    /**
     * 后端是否能签发预签名地址。
     *
     * @return 本地卷返回 {@code false}
     */
    protected boolean supportsPresignedUrl() {
        return true;
    }

    /**
     * 列表结果是否带内容类型（S3 / OSS 的列表接口不返回）。
     *
     * @return 本地卷返回 {@code true}
     */
    protected boolean listReturnsContentType() {
        return false;
    }

    /**
     * 大小未知的上传返回实际字节数，内容、类型、用户元数据都能读回。
     */
    @Test
    void putShouldReportActualSizeAndRoundTripContentAndMetadata() throws IOException {
        byte[] content = "hello object storage".getBytes(StandardCharsets.UTF_8);

        FileObject stored = client().put(BUCKET, "docs/a.txt", new ByteArrayInputStream(content), -1, "text/plain",
                Map.of("Owner", "u-1"));

        assertThat(stored.size()).isEqualTo(content.length);
        assertThat(stored.contentType()).isEqualTo("text/plain");
        try (InputStream in = client().get(BUCKET, "docs/a.txt")) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        ObjectStat stat = client().stat(BUCKET, "docs/a.txt");
        assertThat(stat.size()).isEqualTo(content.length);
        assertThat(stat.contentType()).isEqualTo("text/plain");
        assertThat(stat.lastModified()).isNotNull();
        assertThat(stat.etag()).isNotBlank();
        assertThat(stat.userMetadata()).containsEntry("owner", "u-1");
        assertThat(client().exists(BUCKET, "docs/a.txt")).isTrue();
    }

    /**
     * 大小已知时返回的也是实际字节数；覆盖写入后读到新内容。
     */
    @Test
    void putShouldOverwriteExistingObject() throws IOException {
        client().put(BUCKET, "a.bin", new ByteArrayInputStream(new byte[] {1, 2, 3}), 3, "application/octet-stream");
        FileObject second = client().put(BUCKET, "a.bin", new ByteArrayInputStream(new byte[] {9}), 1,
                "application/octet-stream");

        assertThat(second.size()).isEqualTo(1);
        try (InputStream in = client().get(BUCKET, "a.bin")) {
            assertThat(in.readAllBytes()).containsExactly(9);
        }
        assertThat(client().stat(BUCKET, "a.bin").userMetadata()).isEmpty();
    }

    /**
     * 对象不存在时读取和查询抛出 NOT_FOUND，exists 返回 false，删除幂等。
     */
    @Test
    void missingObjectShouldBeReportedAsNotFound() {
        assertThatThrownBy(() -> client().get(BUCKET, "missing.txt"))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> {
                    assertThat(ex.category()).isEqualTo(ObjectStorageException.Category.NOT_FOUND);
                    assertThat(ex.bucket()).isEqualTo(BUCKET);
                    assertThat(ex.objectKey()).isEqualTo("missing.txt");
                });
        assertThatThrownBy(() -> client().stat(BUCKET, "missing.txt"))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());
        assertThat(client().exists(BUCKET, "missing.txt")).isFalse();
        assertThatCode(() -> client().delete(BUCKET, "missing.txt")).doesNotThrowAnyException();
    }

    /**
     * 删除后对象不再存在。
     */
    @Test
    void deleteShouldRemoveObject() {
        client().put(BUCKET, "tmp/a.txt", new ByteArrayInputStream(new byte[] {1}), 1, "text/plain");

        client().delete(BUCKET, "tmp/a.txt");

        assertThat(client().exists(BUCKET, "tmp/a.txt")).isFalse();
        assertThat(client().list(BUCKET, "tmp/", null, 10).objects()).isEmpty();
    }

    /**
     * 按前缀递归列出，按 key 升序分页，游标原样传回即可取下一页。
     */
    @Test
    void listShouldFilterByPrefixAndPaginateInKeyOrder() {
        for (String key : List.of("img/c.png", "img/a.png", "img/sub/b.png", "doc/x.txt", "img/d.png")) {
            client().put(BUCKET, key, new ByteArrayInputStream(new byte[] {1, 2}), 2, "application/octet-stream");
        }

        List<String> keys = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            ObjectListing page = client().list(BUCKET, "img/", cursor, 2);
            assertThat(page.objects()).hasSizeLessThanOrEqualTo(2);
            page.objects().forEach(object -> {
                keys.add(object.objectKey());
                assertThat(object.size()).isEqualTo(2);
                assertThat(object.bucket()).isEqualTo(BUCKET);
                if (listReturnsContentType()) {
                    assertThat(object.contentType()).isEqualTo("application/octet-stream");
                }
            });
            cursor = page.nextCursor();
            assertThat(page.hasMore()).isEqualTo(cursor != null);
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(keys).containsExactly("img/a.png", "img/c.png", "img/d.png", "img/sub/b.png");
        assertThat(pages).isEqualTo(2);
        assertThat(client().list(BUCKET, null, null, 100).objects()).hasSize(5);
        assertThat(client().list(BUCKET, "none/", null, 100).objects()).isEmpty();
        assertThat(client().list("empty-bucket", null, null, 100).objects()).isEmpty();
    }

    /**
     * 复制保留内容、类型和用户元数据；源对象不存在时抛出 NOT_FOUND。
     */
    @Test
    void copyShouldKeepContentTypeAndMetadata() throws IOException {
        byte[] content = {5, 6, 7, 8};
        client().put(BUCKET, "src/a.bin", new ByteArrayInputStream(content), content.length, "application/x-demo",
                Map.of("trace", "t-9"));

        FileObject copied = client().copy(BUCKET, "src/a.bin", BUCKET, "dst/b.bin");

        assertThat(copied.objectKey()).isEqualTo("dst/b.bin");
        assertThat(copied.size()).isEqualTo(content.length);
        assertThat(copied.contentType()).isEqualTo("application/x-demo");
        try (InputStream in = client().get(BUCKET, "dst/b.bin")) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        ObjectStat stat = client().stat(BUCKET, "dst/b.bin");
        assertThat(stat.contentType()).isEqualTo("application/x-demo");
        assertThat(stat.userMetadata()).containsEntry("trace", "t-9");
        assertThat(client().exists(BUCKET, "src/a.bin")).isTrue();
        assertThatThrownBy(() -> client().copy(BUCKET, "src/missing.bin", BUCKET, "dst/c.bin"))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());
    }

    /**
     * 分片按分片号顺序合并（与上传和传入顺序无关），最终对象带开始上传时声明的类型，大小为实际字节数；
     * 未完成的分片不出现在列表里。
     */
    @Test
    void multipartUploadShouldAssemblePartsInOrder() throws IOException {
        String uploadId = client().initiateMultipartUpload(BUCKET, "big/video.bin", "application/x-demo");
        assertThat(uploadId).isNotBlank();

        UploadedPart second = client().uploadPart(BUCKET, "big/video.bin", uploadId, 2,
                new ByteArrayInputStream("world".getBytes(StandardCharsets.UTF_8)), 5);
        UploadedPart first = client().uploadPart(BUCKET, "big/video.bin", uploadId, 1,
                new ByteArrayInputStream("hello ".getBytes(StandardCharsets.UTF_8)), -1);
        assertThat(first.size()).isEqualTo(6);
        assertThat(first.partNumber()).isEqualTo(1);
        assertThat(second.etag()).isNotBlank();
        assertThat(client().exists(BUCKET, "big/video.bin")).isFalse();
        assertThat(client().list(BUCKET, null, null, 100).objects()).isEmpty();

        FileObject completed = client().completeMultipartUpload(BUCKET, "big/video.bin", uploadId,
                List.of(second, first));

        assertThat(completed.size()).isEqualTo(11);
        assertThat(completed.contentType()).isEqualTo("application/x-demo");
        try (InputStream in = client().get(BUCKET, "big/video.bin")) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello world");
        }
        assertThat(client().list(BUCKET, null, null, 100).objects())
                .extracting(ObjectStat::objectKey).containsExactly("big/video.bin");
        assertThatThrownBy(() -> client().uploadPart(BUCKET, "big/video.bin", uploadId, 3,
                new ByteArrayInputStream(new byte[1]), 1))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());
    }

    /**
     * 放弃分片上传后不留对象且幂等；未知的上传 ID、缺失的分片有明确的错误类别。
     */
    @Test
    void multipartUploadShouldAbortAndRejectUnknownUploadsAndParts() {
        String uploadId = client().initiateMultipartUpload(BUCKET, "big/a.bin", null);
        UploadedPart part = client().uploadPart(BUCKET, "big/a.bin", uploadId, 1,
                new ByteArrayInputStream(new byte[] {1}), 1);

        assertThatThrownBy(() -> client().completeMultipartUpload(BUCKET, "big/a.bin", uploadId,
                List.of(part, new UploadedPart(2, "missing", 1))))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.category())
                        .isEqualTo(ObjectStorageException.Category.INVALID_ARGUMENT));

        client().abortMultipartUpload(BUCKET, "big/a.bin", uploadId);
        assertThatCode(() -> client().abortMultipartUpload(BUCKET, "big/a.bin", uploadId)).doesNotThrowAnyException();
        assertThat(client().exists(BUCKET, "big/a.bin")).isFalse();
        assertThat(client().list(BUCKET, null, null, 100).objects()).isEmpty();
        assertThatThrownBy(() -> client().uploadPart(BUCKET, "big/a.bin", "no-such-upload", 1,
                new ByteArrayInputStream(new byte[1]), 1))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());
        assertThatThrownBy(() -> client().completeMultipartUpload(BUCKET, "big/a.bin", "no-such-upload",
                List.of(part)))
                .isInstanceOfSatisfying(ObjectStorageException.class, ex -> assertThat(ex.isNotFound()).isTrue());
    }

    /**
     * 非法参数在调用后端前就被拒绝。
     */
    @Test
    void invalidArgumentsShouldBeRejectedBeforeReachingTheBackend() {
        InputStream empty = new ByteArrayInputStream(new byte[0]);
        assertThatThrownBy(() -> client().put(BUCKET, "../escape", empty, 0, "text/plain"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().put(BUCKET, "a.txt", empty, 0, "text/plain", Map.of("bad key\r\n", "v")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().stat(BUCKET, "/abs")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().exists(" ", "a.txt")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().list(BUCKET, "../", null, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().list(BUCKET, null, null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().list(BUCKET, null, null, ObjectStorageClient.MAX_LIST_LIMIT + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().copy(BUCKET, "a.txt", BUCKET, "x/../y"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().uploadPart(BUCKET, "a.bin", "id", 0, empty, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().uploadPart(BUCKET, "a.bin", "../id", 1, empty, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().completeMultipartUpload(BUCKET, "a.bin", "id", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().presignedPutUrl(BUCKET, "a.bin", Duration.ofDays(8), "text/plain"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().presignedGetUrl(BUCKET, "a.bin", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 能签名的后端返回 GET / PUT 地址；本地卷没有公开地址，抛出 UnsupportedOperationException。
     */
    @Test
    void presignedUrlsShouldBeIssuedOnlyByBackendsWithPublicEndpoints() {
        if (supportsPresignedUrl()) {
            assertThat(client().presignedGetUrl(BUCKET, "a/b.png", Duration.ofMinutes(5)).toString())
                    .contains("a/b.png");
            assertThat(client().presignedPutUrl(BUCKET, "a/b.png", Duration.ofMinutes(5), "image/png").toString())
                    .contains("a/b.png");
        } else {
            assertThatThrownBy(() -> client().presignedGetUrl(BUCKET, "a/b.png", Duration.ofMinutes(5)))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> client().presignedPutUrl(BUCKET, "a/b.png", Duration.ofMinutes(5), "image/png"))
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    /**
     * 套上策略装饰器后，三个后端对超限、类型伪装、分片合并后的复核表现一致。
     */
    @Test
    void policyShouldBeEnforcedIdenticallyOnEveryBackend() {
        ObjectStorageClient guarded = new PolicyEnforcingObjectStorageClient(client(),
                new StoragePolicy(8, Set.of("image/png", "text/plain"), true, false));
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

        assertThat(guarded.put(BUCKET, "ok.png", new ByteArrayInputStream(png), -1, "image/png").size())
                .isEqualTo(png.length);
        assertThatThrownBy(() -> guarded.put(BUCKET, "big.txt", new ByteArrayInputStream(new byte[9]), -1,
                "text/plain"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exceeds limit");
        // 超限发生在嗅探读取的文件头之后时，由后端实现在读流过程中识别并同样报告为参数非法
        ObjectStorageClient roomy = new PolicyEnforcingObjectStorageClient(client(),
                new StoragePolicy(600, Set.of("text/plain"), true, false));
        assertThatThrownBy(() -> roomy.put(BUCKET, "late.txt", new ByteArrayInputStream(new byte[700]), -1,
                "text/plain"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exceeds limit");
        assertThat(client().exists(BUCKET, "late.txt")).isFalse();
        assertThatThrownBy(() -> guarded.put(BUCKET, "fake.png",
                new ByteArrayInputStream("<html>".getBytes(StandardCharsets.UTF_8)), -1, "image/png"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("detected text/html");
        assertThat(client().exists(BUCKET, "fake.png")).isFalse();

        String uploadId = guarded.initiateMultipartUpload(BUCKET, "multi.png", "image/png");
        UploadedPart part = guarded.uploadPart(BUCKET, "multi.png", uploadId, 1,
                new ByteArrayInputStream("<svg>".getBytes(StandardCharsets.UTF_8)), -1);
        assertThatThrownBy(() -> guarded.completeMultipartUpload(BUCKET, "multi.png", uploadId, List.of(part)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("detected image/svg+xml");
        assertThat(client().exists(BUCKET, "multi.png")).isFalse();

        assertThatThrownBy(() -> guarded.presignedPutUrl(BUCKET, "direct.png", Duration.ofMinutes(1), "image/png"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("presigned PUT");
        assertThat(guarded.copy(BUCKET, "ok.png", BUCKET, "copy.png").size()).isEqualTo(png.length);
    }
}
