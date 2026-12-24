package com.chaos.storage.minio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chaos.storage.FileObject;
import com.chaos.storage.ObjectStat;
import com.chaos.storage.ObjectStorageException;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.time.Duration;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * MinIO 客户端参数处理测试。
 */
class MinioObjectStorageClientTest {

    private final MinioClient minioClient = mock(MinioClient.class);

    /**
     * 大小未知时必须指定分块大小，否则 MinIO SDK 直接报错。
     */
    @Test
    void shouldUsePartSizeWhenSizeUnknown() throws Exception {
        FileObject result = new MinioObjectStorageClient(minioClient)
                .put("bucket", "a.txt", new ByteArrayInputStream(new byte[3]), -1, "text/plain");

        ArgumentCaptor<PutObjectArgs> captor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minioClient).putObject(captor.capture());
        assertThat(captor.getValue().partSize()).isEqualTo(MinioObjectStorageClient.UNKNOWN_SIZE_PART_SIZE);
        assertThat(captor.getValue().objectSize()).isEqualTo(-1);
        // 返回实际读取的字节数而不是调用方声明的 -1；这里的替身不读流，所以是 0（真实读取见契约测试）。
        assertThat(result.size()).isZero();
        assertThat(result.objectKey()).isEqualTo("a.txt");
    }

    /**
     * 大小已知时直接透传对象大小并可读取、删除、预签名与查询元数据。
     */
    @Test
    void shouldSupportKnownSizePutGetDeletePresignedUrlAndStat() throws Exception {
        GetObjectResponse getObjectResponse = mock(GetObjectResponse.class);
        StatObjectResponse statResponse = mock(StatObjectResponse.class);
        ZonedDateTime now = ZonedDateTime.now();
        when(statResponse.contentType()).thenReturn("application/pdf");
        when(statResponse.size()).thenReturn(42L);
        when(statResponse.lastModified()).thenReturn(now);
        when(minioClient.getObject(any(GetObjectArgs.class))).thenReturn(getObjectResponse);
        when(minioClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("https://minio.local/bucket/a.txt?sig=1");
        when(minioClient.statObject(any(StatObjectArgs.class))).thenReturn(statResponse);

        MinioObjectStorageClient client = new MinioObjectStorageClient(minioClient);
        FileObject putResult = client.put("bucket", "a.txt", new ByteArrayInputStream(new byte[4]), 4, "text/plain");
        ArgumentCaptor<PutObjectArgs> putCaptor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minioClient).putObject(putCaptor.capture());
        assertThat(putCaptor.getValue().objectSize()).isEqualTo(4);
        assertThat(putResult.contentType()).isEqualTo("text/plain");

        try (InputStream stream = client.get("bucket", "a.txt")) {
            assertThat(stream).isSameAs(getObjectResponse);
        }
        client.delete("bucket", "a.txt");
        verify(minioClient).removeObject(any(RemoveObjectArgs.class));

        URL presigned = client.presignedGetUrl("bucket", "a.txt", Duration.ofMinutes(5));
        assertThat(presigned.toString()).isEqualTo("https://minio.local/bucket/a.txt?sig=1");

        ObjectStat stat = client.stat("bucket", "a.txt");
        assertThat(stat.contentType()).isEqualTo("application/pdf");
        assertThat(stat.size()).isEqualTo(42L);
        assertThat(stat.lastModified()).isEqualTo(now.toInstant());
    }

    /**
     * SDK 调用失败或预签名 URL 非法时统一包装为 ObjectStorageException。
     */
    @Test
    void shouldWrapSdkAndMalformedUrlFailures() throws Exception {
        when(minioClient.putObject(any(PutObjectArgs.class))).thenThrow(new RuntimeException("put failed"));
        when(minioClient.getObject(any(GetObjectArgs.class))).thenThrow(new RuntimeException("get failed"));
        doThrow(new RuntimeException("delete failed")).when(minioClient).removeObject(any(RemoveObjectArgs.class));
        when(minioClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("not-a-valid-url")
                .thenThrow(new RuntimeException("presign failed"));
        when(minioClient.statObject(any(StatObjectArgs.class))).thenThrow(new RuntimeException("stat failed"));

        MinioObjectStorageClient client = new MinioObjectStorageClient(minioClient);
        assertThatThrownBy(() -> client.put("bucket", "a.txt", new ByteArrayInputStream(new byte[1]), 1, "text/plain"))
                .isInstanceOf(ObjectStorageException.class)
                .hasMessageContaining("MinIO put object failed")
                .hasRootCauseMessage("put failed");
        assertThatThrownBy(() -> client.get("bucket", "a.txt"))
                .isInstanceOf(ObjectStorageException.class)
                .hasMessageContaining("MinIO get object failed")
                .hasRootCauseMessage("get failed");
        assertThatThrownBy(() -> client.delete("bucket", "a.txt"))
                .isInstanceOf(ObjectStorageException.class)
                .hasMessageContaining("MinIO delete object failed")
                .hasRootCauseMessage("delete failed");
        assertThatThrownBy(() -> client.presignedGetUrl("bucket", "a.txt", Duration.ofMinutes(1)))
                .isInstanceOf(ObjectStorageException.class).hasMessageContaining("Invalid MinIO presigned URL");
        assertThatThrownBy(() -> client.presignedGetUrl("bucket", "a.txt", Duration.ofMinutes(1)))
                .isInstanceOf(ObjectStorageException.class)
                .hasMessageContaining("MinIO presigned GET url failed")
                .hasRootCauseMessage("presign failed");
        assertThatThrownBy(() -> client.stat("bucket", "a.txt"))
                .isInstanceOf(ObjectStorageException.class)
                .hasMessageContaining("MinIO stat object failed")
                .hasRootCauseMessage("stat failed");
    }

    /**
     * 按 S3 错误码和异常类型归类：不存在、无权限、参数非法、暂时不可用。
     */
    @Test
    void shouldTranslateErrorCodesIntoCategories() throws Exception {
        MinioObjectStorageClient client = new MinioObjectStorageClient(minioClient);
        java.util.Map<String, ObjectStorageException.Category> expected = java.util.Map.of(
                "NoSuchKey", ObjectStorageException.Category.NOT_FOUND,
                "NoSuchBucket", ObjectStorageException.Category.NOT_FOUND,
                "AccessDenied", ObjectStorageException.Category.ACCESS_DENIED,
                "SignatureDoesNotMatch", ObjectStorageException.Category.ACCESS_DENIED,
                "EntityTooSmall", ObjectStorageException.Category.INVALID_ARGUMENT,
                "SlowDown", ObjectStorageException.Category.UNAVAILABLE,
                "SomethingNew", ObjectStorageException.Category.UNKNOWN);
        for (var entry : expected.entrySet()) {
            io.minio.errors.ErrorResponseException failure = mock(io.minio.errors.ErrorResponseException.class);
            when(failure.errorResponse()).thenReturn(new io.minio.messages.ErrorResponse(
                    entry.getKey(), "message", "bucket", "a.txt", null, null, null));
            org.mockito.Mockito.doAnswer(invocation -> {
                throw failure;
            }).when(minioClient).statObject(any(StatObjectArgs.class));

            assertThatThrownBy(() -> client.stat("bucket", "a.txt"))
                    .as(entry.getKey())
                    .isInstanceOfSatisfying(ObjectStorageException.class,
                            ex -> assertThat(ex.category()).isEqualTo(entry.getValue()));
        }
        org.mockito.Mockito.doAnswer(invocation -> {
            throw new java.io.IOException("connection reset");
        }).when(minioClient).statObject(any(StatObjectArgs.class));
        assertThatThrownBy(() -> client.stat("bucket", "a.txt"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        ex -> assertThat(ex.category()).isEqualTo(ObjectStorageException.Category.UNAVAILABLE));
        // exists 只把"不存在"折叠成 false，其余错误照常抛出
        assertThatThrownBy(() -> client.exists("bucket", "a.txt")).isInstanceOf(ObjectStorageException.class);
        io.minio.errors.ErrorResponseException missing = mock(io.minio.errors.ErrorResponseException.class);
        when(missing.errorResponse()).thenReturn(new io.minio.messages.ErrorResponse(
                "NoSuchKey", "message", "bucket", "a.txt", null, null, null));
        org.mockito.Mockito.doAnswer(invocation -> {
            throw missing;
        }).when(minioClient).statObject(any(StatObjectArgs.class));
        assertThat(client.exists("bucket", "a.txt")).isFalse();
    }

    /**
     * 分片上传的保留前缀不能被当作业务对象读写，列表也不返回其中的对象。
     */
    @Test
    void shouldReserveMultipartPrefix() {
        MinioObjectStorageClient client = new MinioObjectStorageClient(minioClient);
        io.minio.messages.Item hidden = mock(io.minio.messages.Item.class);
        when(hidden.objectName()).thenReturn(".chaos-multipart/u-1/part-00001");
        io.minio.messages.Item visible = mock(io.minio.messages.Item.class);
        when(visible.objectName()).thenReturn("a.txt");
        when(minioClient.listObjects(any(io.minio.ListObjectsArgs.class)))
                .thenReturn(java.util.List.of(new io.minio.Result<>(hidden), new io.minio.Result<>(visible)));

        assertThatThrownBy(() -> client.get("bucket", ".chaos-multipart/u-1/part-00001"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("reserved prefix");
        assertThat(client.list("bucket", null, null, 10).objects())
                .extracting(ObjectStat::objectKey).containsExactly("a.txt");
    }

    /**
     * 属性绑定默认值与 getter/setter 覆盖。
     */
    @Test
    void shouldBindProperties() {
        ChaosMinioProperties props = new ChaosMinioProperties();
        props.setEndpoint("http://127.0.0.1:9000");
        props.setAccessKey("ak");
        props.setSecretKey("sk");
        assertThat(props.getEndpoint()).isEqualTo("http://127.0.0.1:9000");
        assertThat(props.getAccessKey()).isEqualTo("ak");
        assertThat(props.getSecretKey()).isEqualTo("sk");
    }

    /**
     * 非法 key 和 TTL 在调用 SDK 前拒绝。
     */
    @Test
    void shouldValidateArgumentsBeforeCallingSdk() {
        MinioObjectStorageClient client = new MinioObjectStorageClient(minioClient);

        assertThatThrownBy(() -> client.put("bucket", "../x", new ByteArrayInputStream(new byte[1]), 1, "text/plain"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.presignedGetUrl("bucket", "a.txt", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.presignedGetUrl("bucket", "a.txt", Duration.ofDays(30)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(minioClient);
    }

    /**
     * 预签名下载地址默认附带 response-content-disposition=attachment，可按需关闭。
     */
    @Test
    void shouldForceAttachmentDispositionOnPresignedUrlByDefault() throws Exception {
        when(minioClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("https://minio.local/bucket/a.html?sig=1");

        new MinioObjectStorageClient(minioClient).presignedGetUrl("bucket", "a.html", Duration.ofMinutes(1));
        new MinioObjectStorageClient(minioClient, false).presignedGetUrl("bucket", "a.html", Duration.ofMinutes(1));

        org.mockito.ArgumentCaptor<GetPresignedObjectUrlArgs> captor =
                org.mockito.ArgumentCaptor.forClass(GetPresignedObjectUrlArgs.class);
        org.mockito.Mockito.verify(minioClient, org.mockito.Mockito.times(2)).getPresignedObjectUrl(captor.capture());
        assertThat(captor.getAllValues().get(0).extraQueryParams().get("response-content-disposition"))
                .containsExactly("attachment");
        assertThat(captor.getAllValues().get(1).extraQueryParams().containsKey("response-content-disposition")).isFalse();
    }
}
