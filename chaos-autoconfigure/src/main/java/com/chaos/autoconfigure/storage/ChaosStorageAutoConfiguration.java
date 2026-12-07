package com.chaos.autoconfigure.storage;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.PolicyEnforcingObjectStorageClient;
import com.chaos.storage.StoragePolicy;
import com.chaos.storage.minio.ChaosMinioProperties;
import com.chaos.storage.minio.MinioObjectStorageClient;
import com.chaos.storage.oss.ChaosOssProperties;
import com.chaos.storage.oss.OssObjectStorageClient;
import io.minio.MinioClient;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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

/**
 * 对象存储 adapter 自动装配。
 *
 * <p>注册的 {@link ObjectStorageClient} 会包装 {@link PolicyEnforcingObjectStorageClient}，
 * 按 {@code chaos.storage.max-object-size}、{@code chaos.storage.allowed-content-types} 校验上传。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration
@EnableConfigurationProperties(ChaosStorageProperties.class)
@ConditionalOnClass(name = "com.chaos.storage.ObjectStorageClient")
public class ChaosStorageAutoConfiguration {

    /**
     * 根据配置构造上传策略。
     */
    static ObjectStorageClient withPolicy(ObjectStorageClient client, ChaosStorageProperties properties) {
        long maxSize = properties.getMaxObjectSize() == null ? 0 : properties.getMaxObjectSize().toBytes();
        StoragePolicy policy = new StoragePolicy(maxSize, new HashSet<>(properties.getAllowedContentTypes()));
        return new PolicyEnforcingObjectStorageClient(client, policy);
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
            return withPolicy(new OssObjectStorageClient(oss), storageProperties);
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
            return withPolicy(new MinioObjectStorageClient(minioClient), storageProperties);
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
                throw new IllegalStateException(
                        "chaos.storage.local-root-path must be configured when chaos.storage.provider=local");
            }
            return withPolicy(new com.chaos.storage.local.LocalObjectStorageClient(java.nio.file.Path.of(root)),
                    storageProperties);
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
                if (!ProductionSafety.isProductionEnvironment(environment)) {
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
                    ProductionSafety.report(environment, List.of(ProductionSafety.withBeanNames(
                            LocalConfiguration.UNSAFE_LOCAL_STORAGE_MESSAGE,
                            wrappedLocalBeans.toArray(String[]::new))));
                }
            };
        }
    }
}
