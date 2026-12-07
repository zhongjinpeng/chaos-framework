package com.chaos.autoconfigure.cloud.loadbalancer;

import com.chaos.autoconfigure.cloud.nacos.NacosConventions;
import com.chaos.trace.loadbalancer.GrayTagServiceInstanceListSupplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClientSpecification;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Cloud LoadBalancer 全链路灰度选实例自动装配。
 *
 * <p>同时适配 API 网关（{@code lb://}）、Servlet 服务（OpenFeign / {@code @LoadBalanced RestTemplate}）
 * 与 WebFlux 服务（{@code @LoadBalanced WebClient}）。通过注册默认 {@link LoadBalancerClientSpecification}
 * 为所有子负载均衡上下文装饰 {@link GrayTagServiceInstanceListSupplier}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = "com.chaos.autoconfigure.cloud.nacos.ChaosCloudNacosAutoConfiguration",
        beforeName = "org.springframework.cloud.loadbalancer.config.LoadBalancerAutoConfiguration")
@ConditionalOnClass(name = {
        "org.springframework.cloud.loadbalancer.annotation.LoadBalancerClientSpecification",
        "org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier",
        "com.chaos.trace.loadbalancer.GrayTagServiceInstanceListSupplier"
})
@ConditionalOnProperty(prefix = "chaos.cloud.gray", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ChaosGrayLoadBalancerProperties.class)
public class ChaosLoadBalancerAutoConfiguration {

    /**
     * 向全局 {@code LoadBalancerClientFactory} 注册默认灰度路由子上下文规范。
     */
    @Bean(name = "chaosGrayLoadBalancerClientSpecification")
    @ConditionalOnMissingBean(name = "chaosGrayLoadBalancerClientSpecification")
    public LoadBalancerClientSpecification chaosGrayLoadBalancerClientSpecification() {
        return new LoadBalancerClientSpecification(
                "default.chaosGrayLoadBalancer",
                new Class<?>[]{GrayChildContextConfiguration.class});
    }

    /**
     * 注入每个服务专属的 LoadBalancer 子容器，将底层实例列表提供者包装为灰度优先过滤实现。
     */
    @Configuration(proxyBeanMethods = false)
    public static class GrayChildContextConfiguration {

        @Bean
        public static BeanPostProcessor chaosGrayServiceInstanceListSupplierPostProcessor(
                ObjectProvider<ChaosGrayLoadBalancerProperties> propertiesProvider,
                ObjectProvider<NacosConventions> nacosConventionsProvider) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof ServiceInstanceListSupplier supplier
                            && !(bean instanceof GrayTagServiceInstanceListSupplier)) {
                        String metadataKey = resolveMetadataKey(
                                propertiesProvider.getIfAvailable(),
                                nacosConventionsProvider.getIfAvailable());
                        return new GrayTagServiceInstanceListSupplier(supplier, metadataKey);
                    }
                    return bean;
                }
            };
        }

        private static String resolveMetadataKey(
                ChaosGrayLoadBalancerProperties properties,
                NacosConventions nacosConventions) {
            if (properties != null) {
                String configured = properties.getMetadataKey();
                if (configured != null && !configured.isBlank()
                        && !GrayTagServiceInstanceListSupplier.DEFAULT_GRAY_METADATA_KEY.equals(configured)) {
                    return configured;
                }
            }
            if (nacosConventions != null) {
                return nacosConventions.grayMetadataKey();
            }
            return properties != null
                    ? properties.getMetadataKey()
                    : GrayTagServiceInstanceListSupplier.DEFAULT_GRAY_METADATA_KEY;
        }
    }
}
