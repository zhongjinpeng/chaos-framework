package com.chaos.autoconfigure.storage;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.chaos.autoconfigure.diagnostics.ChaosDiagnosticRule;
import com.chaos.autoconfigure.diagnostics.ChaosFeatureReport;
import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.schedule.PeriodicTask;
import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.PolicyEnforcingObjectStorageClient;
import com.chaos.storage.StoragePolicy;
import com.chaos.storage.minio.ChaosMinioProperties;
import com.chaos.storage.minio.MinioObjectStorageClient;
import com.chaos.storage.oss.ChaosOssProperties;
import com.chaos.storage.oss.OssObjectStorageClient;
import io.minio.MinioClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;

/**
 * 对象存储 adapter 自动装配。
 *
 * <p>注册的 {@link ObjectStorageClient} 会包装 {@link PolicyEnforcingObjectStorageClient}，
 * 按 {@code chaos.storage.max-object-size}、{@code chaos.storage.allowed-content-types}、
 * {@code chaos.storage.sniff-content-type}、{@code chaos.storage.presigned-put-enabled} 校验上传。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration
@EnableConfigurationProperties(ChaosStorageProperties.class)
@ConditionalOnClass(name = "com.chaos.storage.ObjectStorageClient")
public class ChaosStorageAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosStorageAutoConfiguration.class);

    /**
     * 启动诊断：生产模式下关闭了上传内容嗅探时告警。
     *
     * <p>关闭后只按调用方声明的内容类型做白名单校验，改个扩展名就能把 HTML、SVG 或可执行文件存进来。</p>
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosStorageContentSniffDiagnosticRule")
    public ChaosDiagnosticRule chaosStorageContentSniffDiagnosticRule(
            ChaosStorageProperties properties, Environment environment) {
        return context -> {
            if (properties.isSniffContentType() || !ProductionSafety.isProductionEnvironment(environment)) {
                return List.of();
            }
            return List.of(new ChaosFeatureReport.Finding(ChaosFeatureReport.Severity.WARN, "storage",
                    "生产环境设置了 chaos.storage.sniff-content-type=false，上传只按声明的内容类型校验，"
                            + "伪造类型即可存入 HTML / SVG / 可执行文件",
                    "删除该配置恢复默认的内容嗅探；确有以标记语言开头的文本要按其他类型保存时，"
                            + "把对应类型加入 chaos.storage.allowed-content-types"));
        };
    }

    /**
     * 根据配置构造上传策略。
     */
    static ObjectStorageClient withPolicy(ObjectStorageClient client, ChaosStorageProperties properties) {
        long maxSize = properties.getMaxObjectSize() == null ? 0 : properties.getMaxObjectSize().toBytes();
        StoragePolicy policy = new StoragePolicy(maxSize, new HashSet<>(properties.getAllowedContentTypes()),
                properties.isSniffContentType(), properties.isPresignedPutEnabled());
        return new PolicyEnforcingObjectStorageClient(client, policy);
    }

    /**
     * 显式配置 {@code chaos.storage.provider=minio} 或 {@code oss} 时校验对应 SDK 是否存在于类路径，避免静默跳过创建。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosStorageProviderVerifier")
    public SmartInitializingSingleton chaosStorageProviderVerifier(
            ChaosStorageProperties properties,
            ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            ClassLoader classLoader = beanFactory.getBeanClassLoader() != null
                    ? beanFactory.getBeanClassLoader()
                    : ChaosStorageAutoConfiguration.class.getClassLoader();
            if (properties.getProvider() == ChaosStorageProperties.Provider.MINIO
                    && !ClassUtils.isPresent("io.minio.MinioClient", classLoader)
                    && beanFactory.getBeanNamesForType(ObjectStorageClient.class, false, false).length == 0) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "已配置 chaos.storage.provider=minio，但类路径缺少 MinIO SDK（io.minio.MinioClient）",
                        "io.minio:minio 为可选依赖，未引入时无法创建 MinioClient 与 ObjectStorageClient",
                        "在应用 POM 中引入 io.minio:minio（版本由 chaos-dependencies BOM 管理），或调整 chaos.storage.provider"));
            }
            if (properties.getProvider() == ChaosStorageProperties.Provider.OSS
                    && !ClassUtils.isPresent("com.aliyun.oss.OSS", classLoader)
                    && beanFactory.getBeanNamesForType(ObjectStorageClient.class, false, false).length == 0) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "已配置 chaos.storage.provider=oss，但类路径缺少阿里云 OSS SDK（com.aliyun.oss.OSS）",
                        "com.aliyun.oss:aliyun-sdk-oss 为可选依赖，未引入时无法创建 OSS 客户端与 ObjectStorageClient",
                        "在应用 POM 中引入 com.aliyun.oss:aliyun-sdk-oss（版本由 chaos-dependencies BOM 管理），或调整 chaos.storage.provider"));
            }
        };
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(OSS.class)
    @ConditionalOnProperty(prefix = "chaos.storage", name = "provider", havingValue = "oss")
    @EnableConfigurationProperties(ChaosOssProperties.class)
    static class OssConfiguration {

        /**
         * 注册阿里云 OSS 客户端（随容器关闭释放连接池线程）。
         */
        @Bean(destroyMethod = "shutdown")
        @ConditionalOnMissingBean
        public OSS ossClient(ChaosOssProperties properties) {
            return new OSSClientBuilder().build(
                    properties.getEndpoint(),
                    properties.getAccessKeyId(),
                    properties.getAccessKeySecret()
            );
        }

        /**
         * 注册阿里云 OSS 对象存储实现。
         */
        @Bean
        @ConditionalOnMissingBean(ObjectStorageClient.class)
        public ObjectStorageClient ossObjectStorageClient(OSS oss, ChaosStorageProperties storageProperties) {
            return withPolicy(new OssObjectStorageClient(oss, storageProperties.isPresignedAttachment()),
                    storageProperties);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MinioClient.class)
    @ConditionalOnProperty(prefix = "chaos.storage", name = "provider", havingValue = "minio")
    @EnableConfigurationProperties(ChaosMinioProperties.class)
    static class MinioConfiguration {

        /**
         * 注册 MinIO 客户端。
         */
        @Bean
        @ConditionalOnMissingBean
        public MinioClient minioClient(ChaosMinioProperties properties) {
            return MinioClient.builder()
                    .endpoint(properties.getEndpoint())
                    .credentials(properties.getAccessKey(), properties.getSecretKey())
                    .build();
        }

        /**
         * 注册 MinIO 对象存储实现。
         */
        @Bean
        @ConditionalOnMissingBean(ObjectStorageClient.class)
        public ObjectStorageClient minioObjectStorageClient(MinioClient minioClient, ChaosStorageProperties storageProperties) {
            return withPolicy(new MinioObjectStorageClient(minioClient, storageProperties.isPresignedAttachment()),
                    storageProperties);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(com.chaos.storage.local.LocalObjectStorageClient.class)
    @ConditionalOnProperty(prefix = "chaos.storage", name = "provider", havingValue = "local")
    static class LocalConfiguration {

        static final String UNSAFE_LOCAL_STORAGE_MESSAGE =
                "chaos-storage: 生产环境不能使用 LocalObjectStorageClient（仅写入单机本地磁盘且不支持预签名 URL，"
                        + "多实例部署会导致节点间文件不可见与重启丢失），请设置 chaos.storage.provider=minio 或 oss";

        /**
         * 注册受控本地卷对象存储实现（仅适用于本地开发或单机验证）。
         */
        @Bean
        @ConditionalOnMissingBean(ObjectStorageClient.class)
        @UnsafeForProduction(value = com.chaos.storage.local.LocalObjectStorageClient.class,
                message = UNSAFE_LOCAL_STORAGE_MESSAGE)
        public ObjectStorageClient localObjectStorageClient(ChaosStorageProperties storageProperties) {
            String root = storageProperties.getLocalRootPath();
            if (root == null || root.isBlank()) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "本地对象存储缺少存储根目录配置",
                        "chaos.storage.local-root-path must be configured when chaos.storage.provider=local（当前为空）",
                        "配置 chaos.storage.local-root-path 为可写目录路径，或将 chaos.storage.provider 切换为 minio / oss"));
            }
            return withPolicy(new com.chaos.storage.local.LocalObjectStorageClient(java.nio.file.Path.of(root)),
                    storageProperties);
        }

        /**
         * 定期清理本地对象存储的崩溃残留（暂存文件、超时未完成的分片上传）。
         *
         * <p>本地卷是实例私有的，每个实例各自清理，不需要分布式锁。</p>
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosLocalStorageCleanupTask")
        @ConditionalOnProperty(prefix = "chaos.storage.local-cleanup", name = "enabled", havingValue = "true",
                matchIfMissing = true)
        public PeriodicTaskLifecycle chaosLocalStorageCleanupTask(ObjectStorageClient objectStorageClient,
                ChaosStorageProperties storageProperties) {
            ChaosStorageProperties.LocalCleanup cleanup = storageProperties.getLocalCleanup();
            Duration interval = cleanup.getInterval();
            Duration initialDelay = interval.compareTo(Duration.ofMinutes(1)) < 0 ? interval : Duration.ofMinutes(1);
            return new PeriodicTaskLifecycle(new PeriodicTask("local-storage-cleanup", initialDelay, interval, () -> {
                ObjectStorageClient target = objectStorageClient instanceof PolicyEnforcingObjectStorageClient enforcing
                        ? enforcing.delegate()
                        : objectStorageClient;
                if (target instanceof com.chaos.storage.local.LocalObjectStorageClient local) {
                    int purged = local.purgeStaleUploads(cleanup.getStaleAfter());
                    if (purged > 0) {
                        LOGGER.info("Purged {} stale local storage upload file(s)", purged);
                    }
                }
            }, null, interval));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            PolicyEnforcingObjectStorageClient.class,
            com.chaos.storage.local.LocalObjectStorageClient.class
    })
    static class ProductionSafetyConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "chaosStorageProductionSafetyChecker")
        SmartInitializingSingleton chaosStorageProductionSafetyChecker(
                Environment environment, ConfigurableListableBeanFactory beanFactory) {
            return () -> {
                if (beanFactory.getBeanNamesForType(ProductionSafetyEnforcer.class, true, false).length == 0) {
                    new ProductionSafetyEnforcer(environment, beanFactory).afterSingletonsInstantiated();
                }
                // 包装后的本机存储要单独检查，放行名单与统一检查一致
                if (!ProductionSafety.isProductionEnvironment(environment)
                        || ProductionSafety.isAllowed(environment, ProductionSafety.unsafeDefaultName(
                                com.chaos.storage.local.LocalObjectStorageClient.class))) {
                    return;
                }
                List<String> wrappedLocalBeans = new ArrayList<>();
                for (String beanName : beanFactory.getBeanNamesForType(
                        PolicyEnforcingObjectStorageClient.class, true, false)) {
                    Object singleton = beanFactory.getSingleton(beanName);
                    if (singleton instanceof PolicyEnforcingObjectStorageClient enforcing
                            && enforcing.delegate() instanceof com.chaos.storage.local.LocalObjectStorageClient) {
                        wrappedLocalBeans.add(beanName);
                    }
                }
                if (!wrappedLocalBeans.isEmpty()) {
                    ProductionSafety.report(environment, List.of(ProductionSafety.withAllowName(
                            ProductionSafety.withBeanNames(LocalConfiguration.UNSAFE_LOCAL_STORAGE_MESSAGE,
                                    wrappedLocalBeans.toArray(String[]::new)),
                            com.chaos.storage.local.LocalObjectStorageClient.class)));
                }
            };
        }
    }
}
