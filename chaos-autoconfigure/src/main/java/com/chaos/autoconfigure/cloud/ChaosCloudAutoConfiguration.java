package com.chaos.autoconfigure.cloud;

import com.chaos.autoconfigure.support.ConditionalOnMode;
import com.chaos.autoconfigure.support.ServiceTokenSettings;
import com.chaos.core.exception.BizException;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.http.client.ClientCredentialsTokenProvider;
import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.ServiceErrorTranslator;
import com.chaos.http.client.ServiceHttpClients;
import com.chaos.http.client.ServiceRestClients;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ChaosFeignErrorDecoder;
import com.chaos.http.client.feign.ChaosFeignResultDecoder;
import com.chaos.http.client.feign.ChaosResilientFeignClient;
import com.chaos.http.client.feign.RemoteServiceErrorCode;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.trace.feign.TraceFeignRequestInterceptor;
import tools.jackson.databind.ObjectMapper;
import feign.Client;
import feign.RequestInterceptor;
import feign.codec.Decoder;
import feign.codec.DefaultErrorDecoder;
import feign.codec.ErrorDecoder;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.openfeign.support.ResponseEntityDecoder;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.client.RestClient;

/**
 * Cloud starter 自动装配。
 *
 * <p>不在自动装配类上声明无参 {@code @EnableFeignClients}（该注解会错误扫描自动装配包路径），
 * 业务应用应在自身启动类显式标注 {@code @EnableFeignClients}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
        beforeName = "org.springframework.cloud.openfeign.FeignAutoConfiguration")
@ConditionalOnClass(name = "com.chaos.http.client.ServiceHttpClients")
@EnableConfigurationProperties({ChaosCloudProperties.class, ChaosResilienceProperties.class})
public class ChaosCloudAutoConfiguration {

    /**
     * 仅在 Servlet 环境存在 {@code HttpServletRequest} 时注册跨线程 Bearer 令牌传播访问器，
     * 避免非 Servlet/WebFlux 应用加载自动装配类时急切触发 Servlet 类加载。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "jakarta.servlet.http.HttpServletRequest")
    static class ServletBearerPropagationConfiguration {

        ServletBearerPropagationConfiguration() {
            RequestBearerTokenProvider.registerContextPropagation();
        }
    }

    /**
     * 服务间受限 HTTP 客户端、{@link ServiceRestClients} 与弹性策略装配。
     *
     * <p>必须先于 {@link FeignTokenConfiguration} 处理，后者按 {@link ServiceTokenProvider} 是否存在决定装配。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @ConditionalOnClass({ServiceHttpClients.class, RestClient.class})
    static class HttpClientConfiguration {

        /**
         * 注册 OpenFeign 调用专用弹性策略注册中心（{@code source="feign"}）。
         */
        @Bean(name = "chaosCloudResilienceRegistry")
        @ConditionalOnProperty(prefix = "chaos.resilience", name = "enabled", havingValue = "true", matchIfMissing = true)
        @ConditionalOnMissingBean(name = "chaosCloudResilienceRegistry")
        public ResilienceRegistry chaosCloudResilienceRegistry(
                ChaosResilienceProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ResilienceRegistry(
                    "feign",
                    properties.toPolicy(),
                    properties.toPolicyOverrides(),
                    metricsProvider.getIfAvailable());
        }

        /**
         * 注册 {@link ServiceHttpClients} 与 {@link ServiceRestClients} 专用弹性策略注册中心（{@code source="http-client"}），
         * 与 OpenFeign 隔离熔断器、舱壁状态及指标标签。
         */
        @Bean(name = "chaosHttpClientResilienceRegistry")
        @ConditionalOnProperty(prefix = "chaos.resilience", name = "enabled", havingValue = "true", matchIfMissing = true)
        @ConditionalOnMissingBean(name = "chaosHttpClientResilienceRegistry")
        public ResilienceRegistry chaosHttpClientResilienceRegistry(
                ChaosResilienceProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ResilienceRegistry(
                    "http-client",
                    properties.toPolicy(),
                    properties.toPolicyOverrides(),
                    metricsProvider.getIfAvailable());
        }

        /**
         * 注册默认下游错误码翻译器，将其转换为 {@link BizException}（供 {@link ServiceRestClients} 与 OpenFeign 共用）。
         */
        @Bean
        @ConditionalOnMissingBean
        public ServiceErrorTranslator chaosServiceErrorTranslator() {
            return (code, message) -> new BizException(new RemoteServiceErrorCode(code, message), message);
        }

        /**
         * 注册带超时、禁止重定向与弹性保护约定的 HTTP 客户端工厂。
         */
        @Bean
        @ConditionalOnMissingBean
        public ServiceHttpClients serviceHttpClients(
                ObjectProvider<RestClient.Builder> builderProvider,
                @Qualifier("chaosHttpClientResilienceRegistry")
                ObjectProvider<ResilienceRegistry> resilienceRegistryProvider) {
            return new ServiceHttpClients(
                    // Boot 的 RestClient.Builder 为原型作用域，已应用观测等 RestClientCustomizer；缺失时退回裸构建器
                    builderProvider.getIfAvailable(RestClient::builder),
                    resilienceRegistryProvider.getIfAvailable());
        }

        /**
         * 以本服务身份申请 {@code client_credentials} 令牌。
         */
        @Bean
        @ConditionalOnMissingBean(ServiceTokenProvider.class)
        @ConditionalOnMode(property = "chaos.cloud.service-token.mode", value = "client-credentials")
        public ServiceTokenProvider clientCredentialsTokenProvider(
                ServiceHttpClients serviceHttpClients, ChaosCloudProperties properties) {
            ChaosCloudProperties.ServiceToken token = properties.getServiceToken();
            ServiceTokenSettings.requireClientCredentials("chaos.cloud.service-token",
                    token.getAuthServerUrl(), token.getClientId(), token.getClientSecret());
            return new ClientCredentialsTokenProvider(token.getAuthServerUrl(), token.getClientId(),
                    token.getClientSecret(), token.getScope(), serviceHttpClients);
        }

        /**
         * 透传当前 Servlet 请求的用户令牌。
         */
        @Bean
        @ConditionalOnClass(name = "jakarta.servlet.http.HttpServletRequest")
        @ConditionalOnMissingBean(ServiceTokenProvider.class)
        @ConditionalOnMode(property = "chaos.cloud.service-token.mode", value = "relay")
        public ServiceTokenProvider requestBearerTokenProvider() {
            return new RequestBearerTokenProvider();
        }

        /**
         * 注册受治理 {@link RestClient} 与 {@code @HttpExchange} 声明式代理工厂。
         */
        @Bean
        @ConditionalOnMissingBean
        public ServiceRestClients serviceRestClients(
                ServiceHttpClients serviceHttpClients,
                ObjectProvider<ServiceTokenProvider> tokenProvider,
                ObjectProvider<ObjectMapper> objectMapperProvider,
                ServiceErrorTranslator errorTranslator,
                ChaosCloudProperties properties) {
            return new ServiceRestClients(
                    serviceHttpClients,
                    tokenProvider.getIfAvailable(),
                    objectMapperProvider.getIfAvailable(ObjectMapper::new),
                    errorTranslator,
                    properties.getFeign().isUnwrapResult())
                    .setIdentityHeaderTargets(com.chaos.http.client.IdentityHeaderTargets.withHosts(
                            properties.getFeign().getIdentityHeaderHosts()));
        }
    }

    /**
     * OpenFeign Trace 请求头透传装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({RequestInterceptor.class, TraceFeignRequestInterceptor.class})
    static class FeignTraceConfiguration {

        /**
         * 注册 OpenFeign 出站 trace 透传拦截器。
         */
        @Bean
        @ConditionalOnMissingBean
        public TraceFeignRequestInterceptor traceFeignRequestInterceptor(ChaosCloudProperties properties) {
            return new TraceFeignRequestInterceptor(properties.getFeign().getIdentityHeaderHosts());
        }
    }

    /**
     * OpenFeign 服务间 Bearer 令牌透传/申请拦截器装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({RequestInterceptor.class, ServiceTokenFeignInterceptor.class})
    static class FeignTokenConfiguration {

        /**
         * 当容器中存在 {@link ServiceTokenProvider} 时自动注册 OpenFeign 服务令牌拦截器。
         */
        @Bean
        @ConditionalOnBean(ServiceTokenProvider.class)
        @ConditionalOnMissingBean(ServiceTokenFeignInterceptor.class)
        public ServiceTokenFeignInterceptor serviceTokenFeignInterceptor(ServiceTokenProvider serviceTokenProvider) {
            return new ServiceTokenFeignInterceptor(serviceTokenProvider);
        }
    }

    /**
     * OpenFeign 统一响应解包与错误码翻译装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            Decoder.class,
            ErrorDecoder.class,
            SpringDecoder.class,
            ResponseEntityDecoder.class,
            FeignHttpMessageConverters.class,
            ChaosFeignResultDecoder.class,
            ObjectMapper.class
    })
    static class FeignCodecConfiguration {

        /**
         * 注册 OpenFeign 错误响应解码器。
         *
         * <p>存在 {@link ServiceTokenProvider} 时，下游返回 401 会让本次携带的服务令牌失效，下一次调用重新获取，
         * 不必等本地缓存过期。</p>
         */
        @Bean
        @ConditionalOnMissingBean
        public ErrorDecoder chaosFeignErrorDecoder(
                ObjectProvider<ObjectMapper> objectMapperProvider,
                ServiceErrorTranslator errorTranslator,
                ObjectProvider<ServiceTokenProvider> tokenProvider) {
            return new ChaosFeignErrorDecoder(objectMapperProvider.getIfAvailable(ObjectMapper::new), errorTranslator,
                    new DefaultErrorDecoder(), tokenProvider.getIfAvailable());
        }

        /**
         * 注册 OpenFeign Result 信封自动拆包解码器。
         */
        @Bean
        @ConditionalOnProperty(prefix = "chaos.cloud.feign", name = "unwrap-result", havingValue = "true", matchIfMissing = true)
        @ConditionalOnMissingBean(Decoder.class)
        public Decoder chaosFeignResultDecoder(
                ObjectProvider<FeignHttpMessageConverters> messageConverters,
                ObjectProvider<ObjectMapper> objectMapperProvider,
                ServiceErrorTranslator errorTranslator) {
            Decoder springDecoder = new ResponseEntityDecoder(new SpringDecoder(messageConverters));
            return new ChaosFeignResultDecoder(
                    springDecoder,
                    objectMapperProvider.getIfAvailable(ObjectMapper::new),
                    errorTranslator);
        }
    }

    /**
     * OpenFeign 客户端熔断与舱壁包装配置。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({Client.class, ChaosResilientFeignClient.class, ResilienceRegistry.class})
    @ConditionalOnProperty(prefix = "chaos.resilience", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class ResilientFeignConfiguration {

        @Bean(name = "chaosResilientFeignClientPostProcessor")
        @ConditionalOnMissingBean(name = "chaosResilientFeignClientPostProcessor")
        static BeanPostProcessor chaosResilientFeignClientPostProcessor(
                @Qualifier("chaosCloudResilienceRegistry")
                ObjectProvider<ResilienceRegistry> registryProvider) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof Client client && !(bean instanceof ChaosResilientFeignClient)) {
                        ResilienceRegistry registry = registryProvider.getIfAvailable();
                        if (registry != null) {
                            return new ChaosResilientFeignClient(client, registry);
                        }
                    }
                    return bean;
                }
            };
        }
    }
}
