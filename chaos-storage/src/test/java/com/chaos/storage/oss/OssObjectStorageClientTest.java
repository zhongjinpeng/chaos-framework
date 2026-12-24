package com.chaos.storage.oss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.aliyun.oss.OSS;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.ObjectMetadata;
import com.chaos.storage.FileObject;
import com.chaos.storage.ObjectStorageException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * OSS 客户端参数处理测试。
 */
class OssObjectStorageClientTest {

    private final OSS oss = mock(OSS.class);

    /**
     * 大小未知时不应设置 Content-Length。
     */
    @Test
    void shouldNotSetContentLengthWhenSizeUnknown() {
        FileObject result = new OssObjectStorageClient(oss)
                .put("bucket", "a.txt", new ByteArrayInputStream(new byte[3]), -1, "text/plain");

        ArgumentCaptor<ObjectMetadata> captor = ArgumentCaptor.forClass(ObjectMetadata.class);
        verify(oss).putObject(eq("bucket"), eq("a.txt"), any(InputStream.class), captor.capture());
        assertThat(captor.getValue().getRawMetadata()).doesNotContainKey("Content-Length");
        assertThat(captor.getValue().getContentType()).isEqualTo("text/plain");
        // 返回实际读取的字节数而不是调用方声明的 -1；这里的替身不读流，所以是 0（真实读取见契约测试）。
        assertThat(result.size()).isZero();
    }

    /**
     * 大小已知或内容类型为空白时应正确处理元数据，并支持读取、删除与预签名 URL。
     */
    @Test
    void shouldHandleKnownSizeBlankContentTypeGetDeleteAndPresignedUrl() throws Exception {
        OSSObject ossObject = mock(OSSObject.class);
        InputStream expectedStream = new ByteArrayInputStream(new byte[]{1, 2});
        when(ossObject.getObjectContent()).thenReturn(expectedStream);
        when(oss.getObject("bucket", "b.bin")).thenReturn(ossObject);
        URL expectedUrl = URI.create("https://oss.local/bucket/b.bin?Expires=123").toURL();
        when(oss.generatePresignedUrl(any(GeneratePresignedUrlRequest.class))).thenReturn(expectedUrl);

        OssObjectStorageClient client = new OssObjectStorageClient(oss);
        FileObject putResult = client.put("bucket", "b.bin", new ByteArrayInputStream(new byte[]{1, 2}), 2, "  ");
        ArgumentCaptor<ObjectMetadata> captor = ArgumentCaptor.forClass(ObjectMetadata.class);
        verify(oss).putObject(eq("bucket"), eq("b.bin"), any(InputStream.class), captor.capture());
        assertThat(captor.getValue().getContentLength()).isEqualTo(2);
        assertThat(captor.getValue().getContentType()).isNull();
        assertThat(putResult.objectKey()).isEqualTo("b.bin");

        client.put("bucket", "c.bin", new ByteArrayInputStream(new byte[0]), 0, null);

        assertThat(client.get("bucket", "b.bin")).isSameAs(expectedStream);
        client.delete("bucket", "b.bin");
        verify(oss).deleteObject("bucket", "b.bin");
        assertThat(client.presignedGetUrl("bucket", "b.bin", Duration.ofMinutes(10))).isEqualTo(expectedUrl);
    }

    /**
     * OSS 服务端错误按错误码归类，客户端侧错误（网络、超时）视为暂时不可用；原始异常保留在 cause。
     */
    @Test
    void shouldTranslateSdkFailuresIntoCategories() {
        OssObjectStorageClient client = new OssObjectStorageClient(oss);
        java.util.Map<String, ObjectStorageException.Category> expected = java.util.Map.of(
                "NoSuchKey", ObjectStorageException.Category.NOT_FOUND,
                "NoSuchUpload", ObjectStorageException.Category.NOT_FOUND,
                "AccessDenied", ObjectStorageException.Category.ACCESS_DENIED,
                "InvalidPart", ObjectStorageException.Category.INVALID_ARGUMENT,
                "InternalError", ObjectStorageException.Category.UNAVAILABLE,
                "SomethingNew", ObjectStorageException.Category.UNKNOWN);
        for (var entry : expected.entrySet()) {
            com.aliyun.oss.OSSException failure = new com.aliyun.oss.OSSException(
                    "message", entry.getKey(), "request-id", "host-id", null, null, "GET");
            when(oss.getObject("bucket", "a.txt")).thenThrow(failure);

            assertThatThrownBy(() -> client.get("bucket", "a.txt"))
                    .as(entry.getKey())
                    .isInstanceOfSatisfying(ObjectStorageException.class, ex -> {
                        assertThat(ex.category()).isEqualTo(entry.getValue());
                        assertThat(ex).hasCause(failure).hasMessageContaining("OSS get object failed");
                    });
            org.mockito.Mockito.reset(oss);
        }
        when(oss.deleteObject("bucket", "a.txt")).thenThrow(new com.aliyun.oss.ClientException("connect timed out"));
        assertThatThrownBy(() -> client.delete("bucket", "a.txt"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        ex -> assertThat(ex.category()).isEqualTo(ObjectStorageException.Category.UNAVAILABLE));
    }

    /**
     * 预签名 PUT 使用 PUT 方法并把内容类型带进签名。
     */
    @Test
    void shouldSignContentTypeIntoPresignedPutUrl() throws Exception {
        when(oss.generatePresignedUrl(any(GeneratePresignedUrlRequest.class)))
                .thenReturn(URI.create("https://oss.local/bucket/a.png").toURL());

        new OssObjectStorageClient(oss).presignedPutUrl("bucket", "a.png", Duration.ofMinutes(1), "image/png");

        ArgumentCaptor<GeneratePresignedUrlRequest> captor = ArgumentCaptor.forClass(GeneratePresignedUrlRequest.class);
        verify(oss).generatePresignedUrl(captor.capture());
        assertThat(captor.getValue().getMethod()).isEqualTo(com.aliyun.oss.HttpMethod.PUT);
        assertThat(captor.getValue().getContentType()).isEqualTo("image/png");
    }

    /**
     * 属性绑定 getter/setter 覆盖。
     */
    @Test
    void shouldBindProperties() {
        ChaosOssProperties props = new ChaosOssProperties();
        props.setEndpoint("https://oss-cn-hangzhou.aliyuncs.com");
        props.setAccessKeyId("ak");
        props.setAccessKeySecret("sk");
        assertThat(props.getEndpoint()).isEqualTo("https://oss-cn-hangzhou.aliyuncs.com");
        assertThat(props.getAccessKeyId()).isEqualTo("ak");
        assertThat(props.getAccessKeySecret()).isEqualTo("sk");
    }

    /**
     * 非法 key 和 TTL 在调用 SDK 前拒绝。
     */
    @Test
    void shouldValidateArgumentsBeforeCallingSdk() {
        OssObjectStorageClient client = new OssObjectStorageClient(oss);

        assertThatThrownBy(() -> client.delete("bucket", "/etc/passwd")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.presignedGetUrl("bucket", "a.txt", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(oss);
    }

    /**
     * 预签名下载地址默认覆盖 Content-Disposition 为 attachment，可按需关闭。
     */
    @Test
    void shouldForceAttachmentDispositionOnPresignedUrlByDefault() throws Exception {
        when(oss.generatePresignedUrl(any(GeneratePresignedUrlRequest.class)))
                .thenReturn(URI.create("https://oss.local/bucket/a.html").toURL());

        new OssObjectStorageClient(oss).presignedGetUrl("bucket", "a.html", Duration.ofMinutes(1));
        new OssObjectStorageClient(oss, false).presignedGetUrl("bucket", "a.html", Duration.ofMinutes(1));

        ArgumentCaptor<GeneratePresignedUrlRequest> captor = ArgumentCaptor.forClass(GeneratePresignedUrlRequest.class);
        verify(oss, org.mockito.Mockito.times(2)).generatePresignedUrl(captor.capture());
        assertThat(captor.getAllValues().get(0).getResponseHeaders().getContentDisposition()).isEqualTo("attachment");
        assertThat(captor.getAllValues().get(1).getResponseHeaders().getContentDisposition()).isNull();
    }
}
