package com.chaos.storage.minio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.storage.FileObject;
import com.chaos.storage.ObjectStat;
import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.PolicyEnforcingObjectStorageClient;
import com.chaos.storage.StoragePolicy;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * MinIO 对象存储客户端与策略装饰器真实容器集成测试。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class MinioObjectStorageClientIT {

    private static final String BUCKET = "chaos-it-bucket";

    private static final String ACCESS_KEY = "minioadmin";

    private static final String SECRET_KEY = "minioadmin123";

    /**
     * 官方 {@code minio/minio} 镜像已不能公开拉取，改用相同 MinIO 版本的 Bitnami 归档镜像；它自带启动命令，不要再传 {@code server}。
     */
    @Container
    private static final GenericContainer<?> MINIO = new GenericContainer<>(
            DockerImageName.parse("bitnamilegacy/minio:2024.11.7-debian-12-r2"))
            .withEnv("MINIO_ROOT_USER", ACCESS_KEY)
            .withEnv("MINIO_ROOT_PASSWORD", SECRET_KEY)
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));

    private static MinioObjectStorageClient minioStorageClient;

    private static ObjectStorageClient policyClient;

    @BeforeAll
    static void setUp() throws Exception {
        String endpoint = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        MinioClient minioClient = MinioClient.builder()
                .endpoint(endpoint)
                .credentials(ACCESS_KEY, SECRET_KEY)
                .build();
        minioClient.makeBucket(MakeBucketArgs.builder().bucket(BUCKET).build());
        minioStorageClient = new MinioObjectStorageClient(minioClient);
        policyClient = new PolicyEnforcingObjectStorageClient(
                minioStorageClient,
                new StoragePolicy(1024L, Set.of("text/csv", "application/octet-stream")));
    }

    @Test
    void shouldPutStatGetPresignDownloadAndDeleteAgainstRealMinio() throws Exception {
        byte[] content = "id,amount\n1001,99.50\n".getBytes(StandardCharsets.UTF_8);
        String key = "exports/2026/12/orders.csv";

        FileObject stored = policyClient.put(
                BUCKET, key, new ByteArrayInputStream(content), content.length, "text/csv");
        assertThat(stored.bucket()).isEqualTo(BUCKET);
        assertThat(stored.objectKey()).isEqualTo(key);

        ObjectStat stat = minioStorageClient.stat(BUCKET, key);
        assertThat(stat.size()).isEqualTo(content.length);

        try (InputStream in = policyClient.get(BUCKET, key)) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }

        URL presignedUrl = policyClient.presignedGetUrl(BUCKET, key, Duration.ofMinutes(5));
        HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(presignedUrl.toURI()).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(content);

        policyClient.delete(BUCKET, key);
        assertThatThrownBy(() -> policyClient.get(BUCKET, key))
                .isInstanceOfSatisfying(com.chaos.storage.ObjectStorageException.class,
                        ex -> assertThat(ex.isNotFound()).isTrue());
    }

    @Test
    void shouldRejectDisallowedContentTypeAndOversizedPayloads() {
        byte[] small = "<h1>evil</h1>".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> policyClient.put(
                BUCKET, "blocked/evil.html", new ByteArrayInputStream(small), small.length, "text/html"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("contentType is not allowed");

        byte[] oversized = new byte[2048];
        assertThatThrownBy(() -> policyClient.put(
                BUCKET, "blocked/huge.bin", new ByteArrayInputStream(oversized), oversized.length, "application/octet-stream"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("object size exceeds limit");

        assertThatThrownBy(() -> policyClient.put(
                BUCKET, "blocked/stream-huge.bin", new ByteArrayInputStream(oversized), -1L, "application/octet-stream"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("object size exceeds limit");
    }
}
