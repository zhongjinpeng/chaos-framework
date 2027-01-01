package com.chaos.autoconfigure.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aliyun.oss.OSS;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.PolicyEnforcingObjectStorageClient;
import com.chaos.storage.local.LocalObjectStorageClient;
import io.minio.MinioClient;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 对象存储自动装配测试。
 */
class ChaosStorageAutoConfigurationTest {

    @TempDir
    Path tempDir;

    /**
     * 生产模式下关闭内容嗅探应在启动报告里告警；默认开启或非生产模式不告警。
     */
    @Test
    void shouldWarnWhenContentSniffingDisabledInProduction() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true",
                        "chaos.storage.sniff-content-type=false")
                .run(context -> assertThat(sniffFindings(context))
                        .singleElement()
                        .satisfies(finding -> {
                            assertThat(finding.severity())
                                    .isEqualTo(com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Severity.WARN);
                            assertThat(finding.problem()).contains("chaos.storage.sniff-content-type");
                        }));
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(sniffFindings(context)).isEmpty());
        contextRunner.withPropertyValues("chaos.storage.sniff-content-type=false")
                .run(context -> assertThat(sniffFindings(context)).isEmpty());
    }

    private static java.util.List<com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Finding> sniffFindings(
            org.springframework.context.ApplicationContext context) {
        return context.getBean("chaosStorageContentSniffDiagnosticRule",
                com.chaos.autoconfigure.diagnostics.ChaosDiagnosticRule.class).evaluate(null);
    }

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosStorageAutoConfiguration.class));

    /**
     * 未显式选择 provider 时不应自动创建任何对象存储客户端。
     */
    @Test
    void shouldNotRegisterClientWhenProviderIsNotConfigured() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosStorageProperties.class);
            assertThat(context).doesNotHaveBean(ObjectStorageClient.class);
            assertThat(context).doesNotHaveBean(OSS.class);
            assertThat(context).doesNotHaveBean(MinioClient.class);
        });
    }

    /**
     * provider=minio 时只注册 MinIO 客户端和 ObjectStorageClient。
     */
    @Test
    void shouldRegisterMinioClientWhenProviderIsMinio() {
        contextRunner.withPropertyValues(
                        "chaos.storage.provider=minio",
                        "chaos.storage.minio.endpoint=http://localhost:9000",
                        "chaos.storage.minio.access-key=minio",
                        "chaos.storage.minio.secret-key=minio123"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(MinioClient.class);
                    assertThat(context).hasSingleBean(ObjectStorageClient.class);
                    assertThat(context).doesNotHaveBean(OSS.class);
                });
    }

    /**
     * 配置了上传限制时应拒绝超限对象和非白名单类型。
     */
    @Test
    void shouldEnforceUploadPolicy() {
        contextRunner.withPropertyValues(
                        "chaos.storage.provider=minio",
                        "chaos.storage.minio.endpoint=http://localhost:9000",
                        "chaos.storage.minio.access-key=minio",
                        "chaos.storage.minio.secret-key=minio123",
                        "chaos.storage.max-object-size=1KB",
                        "chaos.storage.allowed-content-types=image/*"
                )
                .run(context -> {
                    ObjectStorageClient client = context.getBean(ObjectStorageClient.class);
                    assertThat(client).isInstanceOf(PolicyEnforcingObjectStorageClient.class);
                    assertThatThrownBy(() -> client.put("bucket", "a.txt", new ByteArrayInputStream(new byte[1]), 1, "text/plain"))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("contentType");
                    assertThatThrownBy(() -> client.put("bucket", "a.png", new ByteArrayInputStream(new byte[2048]), 2048, "image/png"))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("exceeds");
                });
    }

    /**
     * 默认开启魔数嗅探、关闭预签名 PUT 直传；本地存储注册残留清理任务，三项都可以通过配置调整。
     */
    @Test
    void shouldSniffContentAndDisablePresignedPutByDefault() {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        contextRunner.withPropertyValues(
                        "chaos.storage.provider=local",
                        "chaos.storage.local-root-path=" + tempDir)
                .run(context -> {
                    PolicyEnforcingObjectStorageClient client =
                            (PolicyEnforcingObjectStorageClient) context.getBean(ObjectStorageClient.class);
                    assertThat(client.policy().sniffContentType()).isTrue();
                    assertThat(client.policy().allowPresignedPut()).isFalse();
                    assertThatThrownBy(() -> client.put("bucket", "a.png", new ByteArrayInputStream(html), html.length,
                            "image/png"))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("detected text/html");
                    assertThatThrownBy(() -> client.presignedPutUrl("bucket", "a.png",
                            java.time.Duration.ofMinutes(5), "image/png"))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("chaos.storage.presigned-put-enabled");
                    assertThat(context).hasBean("chaosLocalStorageCleanupTask");
                    assertThat(context.getBean("chaosLocalStorageCleanupTask",
                            com.chaos.autoconfigure.support.PeriodicTaskLifecycle.class).task().runOnce()).isTrue();
                });
        contextRunner.withPropertyValues(
                        "chaos.storage.provider=local",
                        "chaos.storage.local-root-path=" + tempDir,
                        "chaos.storage.sniff-content-type=false",
                        "chaos.storage.presigned-put-enabled=true",
                        "chaos.storage.local-cleanup.enabled=false")
                .run(context -> {
                    PolicyEnforcingObjectStorageClient client =
                            (PolicyEnforcingObjectStorageClient) context.getBean(ObjectStorageClient.class);
                    assertThat(client.policy().sniffContentType()).isFalse();
                    assertThat(client.policy().allowPresignedPut()).isTrue();
                    assertThat(client.put("bucket", "b.png", new ByteArrayInputStream(html), html.length, "image/png")
                            .size()).isEqualTo(html.length);
                    assertThat(context).doesNotHaveBean("chaosLocalStorageCleanupTask");
                });
    }

    /**
     * provider=oss 时只注册 OSS 客户端和 ObjectStorageClient。
     */
    @Test
    void shouldRegisterOssClientWhenProviderIsOss() {
        contextRunner.withPropertyValues(
                        "chaos.storage.provider=oss",
                        "chaos.storage.oss.endpoint=https://oss-cn-hangzhou.aliyuncs.com",
                        "chaos.storage.oss.access-key-id=test-access-key",
                        "chaos.storage.oss.access-key-secret=test-access-secret"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(OSS.class);
                    assertThat(context).hasSingleBean(ObjectStorageClient.class);
                    assertThat(context).doesNotHaveBean(MinioClient.class);
                });
    }

    /**
     * provider=local 在开发模式下注册包装后的 LocalObjectStorageClient，在生产模式下默认阻断启动。
     */
    @Test
    void shouldRejectLocalProviderInProductionMode() {
        contextRunner.withPropertyValues(
                        "chaos.storage.provider=local",
                        "chaos.storage.local-root-path=" + tempDir
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(ObjectStorageClient.class);
                    PolicyEnforcingObjectStorageClient client =
                            (PolicyEnforcingObjectStorageClient) context.getBean(ObjectStorageClient.class);
                    assertThat(client.delegate()).isInstanceOf(LocalObjectStorageClient.class);
                });

        contextRunner.withPropertyValues(
                        "chaos.storage.provider=local",
                        "chaos.storage.local-root-path=" + tempDir,
                        "chaos.production-safety.production-mode=true"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .isInstanceOf(ChaosDiagnosticException.class)
                            .hasStackTraceContaining("LocalObjectStorageClient")
                            .hasStackTraceContaining("放行名称：local-object-storage-client");
                });
    }

    /** 单副本部署可以具名放行本机存储；放行其他名称不起作用。 */
    @Test
    void shouldAllowLocalProviderInProductionOnlyWhenNamed() {
        ApplicationContextRunner production = contextRunner.withPropertyValues(
                "chaos.storage.provider=local",
                "chaos.storage.local-root-path=" + tempDir,
                "chaos.production-safety.production-mode=true");

        production.withPropertyValues(
                        "chaos.production-safety.allowed-unsafe-defaults=local-object-storage-client")
                .run(context -> assertThat(context).hasNotFailed());
        production.withPropertyValues("chaos.production-safety.allowed-unsafe-defaults=local-job-runner")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldFailFastWithDiagnosticWhenProviderSdkIsMissingOrLocalRootPathBlank() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(MinioClient.class))
                .withPropertyValues("chaos.storage.provider=minio")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("io.minio:minio"));

        contextRunner
                .withClassLoader(new FilteredClassLoader(OSS.class))
                .withPropertyValues("chaos.storage.provider=oss")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("com.aliyun.oss:aliyun-sdk-oss"));

        contextRunner
                .withPropertyValues("chaos.storage.provider=local")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.storage.local-root-path"));
    }
}
