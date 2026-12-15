package com.chaos.autoconfigure.diagnostics;

import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.ClassUtils;

/**
 * Chaos 运行诊断自动装配：启动报告、Actuator 健康详情与 Web 运行栈检查。
 *
 * <p>只依赖 Spring Boot 与 chaos-core，任何 chaos 功能库都可以缺失；actuator 端点放在受
 * {@code @ConditionalOnClass} 保护的嵌套配置中。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration
@EnableConfigurationProperties(ChaosDiagnosticsProperties.class)
public class ChaosDiagnosticsAutoConfiguration {

    static final String CHAOS_GATEWAY_MARKER = "com.chaos.gateway.config.ChaosGatewayProperties";

    static final String CHAOS_WEB_MARKER = "com.chaos.web.filter.TraceFilter";

    static final String CHAOS_WEB_REACTIVE_MARKER = "com.chaos.web.reactive.filter.ReactiveTraceWebFilter";

    private static final String HEALTH_DEFAULTS_PROPERTY_SOURCE = "chaosHealthDefaults";

    /**
     * 启动最早期检查 2.0.0 已改名或删除的旧配置键（含列表 / Map 子键与环境变量写法），存在即阻断启动。
     *
     * <p>2.0.0 不再兼容旧键：旧键静默失效比启动失败更难排查，例如旧的网关 JWT 地址失效后会变成全站 401。
     * 映射见 {@code META-INF/chaos/renamed-properties.properties}，迁移脚本为 {@code scripts/migrate-config.py}。</p>
     */
    @Bean
    static BeanFactoryPostProcessor chaosRenamedPropertiesCheck(Environment environment) {
        return beanFactory -> ChaosRenamedProperties.load().check(environment);
    }

    /**
     * 向 Spring 环境追加低优先级健康检查默认值，业务配置仍可覆盖。
     *
     * <p>安全分级：开发环境下默认展示健康详情便于本地排障；生产模式下默认切换为 {@code when_authorized}
     * 并开启 {@code probes.enabled=true}，防止匿名 {@code /actuator/health} 泄露敏感运行环境信息，同时保证容器探针可用。</p>
     */
    @Bean
    static BeanFactoryPostProcessor chaosHealthDefaults(ConfigurableEnvironment environment) {
        return beanFactory -> {
            if (!environment.getPropertySources().contains(HEALTH_DEFAULTS_PROPERTY_SOURCE)) {
                boolean production = ProductionSafety.isProductionMode(environment);
                Map<String, Object> defaults = new LinkedHashMap<>();
                defaults.put("management.endpoint.health.show-components", production ? "when_authorized" : "always");
                defaults.put("management.endpoint.health.show-details", production ? "when_authorized" : "always");
                defaults.put("management.endpoint.health.probes.enabled", true);
                defaults.put("management.health.ping.enabled", false);
                defaults.put("management.health.refresh.enabled", false);
                defaults.put("management.health.ssl.enabled", false);
                defaults.put("spring.cloud.discovery.client.composite-indicator.enabled", false);
                defaults.put("spring.cloud.discovery.client.health-indicator.enabled", false);
                environment.getPropertySources().addLast(
                        new MapPropertySource(HEALTH_DEFAULTS_PROPERTY_SOURCE, Map.copyOf(defaults)));
            }
        };
    }

    /**
     * 注册报告构建器，汇总内置规则与业务自定义的 {@link ChaosDiagnosticRule} Bean。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChaosFeatureReporter chaosFeatureReporter(
            ConfigurableListableBeanFactory beanFactory,
            Environment environment,
            ApplicationContext applicationContext,
            ChaosDiagnosticsProperties properties,
            ObjectProvider<ChaosDiagnosticRule> customRules,
            ObjectProvider<ChaosStartupIdentifierContributor> identifierContributors) {
        List<ChaosDiagnosticRule> rules = new ArrayList<>(ChaosBuiltInDiagnosticRules.all());
        customRules.orderedStream().forEach(rules::add);
        boolean includeDetails = resolveIncludeConfigurationDetails(environment, properties);
        return new ChaosFeatureReporter(
                beanFactory,
                environment,
                applicationContext,
                rules,
                properties.getStartupReport().getIdentifiers(),
                identifierContributors.orderedStream().toList(),
                includeDetails);
    }

    private static boolean resolveIncludeConfigurationDetails(
            Environment environment, ChaosDiagnosticsProperties properties) {
        if (!ProductionSafety.isProductionMode(environment)) {
            return properties.getRuntimeHealth().isIncludeConfigurationDetails();
        }
        String explicit = environment.getProperty("chaos.diagnostics.runtime-health.include-configuration-details");
        return explicit != null && Boolean.parseBoolean(explicit);
    }

    /**
     * 启动完成后输出一次启动报告。
     */
    @Bean
    @ConditionalOnProperty(prefix = "chaos.diagnostics", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ChaosStartupReportLogger chaosStartupReportLogger(
            ApplicationContext applicationContext,
            ChaosFeatureReporter reporter,
            ChaosDiagnosticsProperties properties) {
        return new ChaosStartupReportLogger(applicationContext, reporter, properties.getStartupReport().getLevel());
    }

    /**
     * 全局兜底注册统一生产安全检查器，确保任意模块声明的 {@code @UnsafeForProduction} Bean 在生产模式下均受控。
     */
    @Bean
    @ConditionalOnMissingBean(ProductionSafetyEnforcer.class)
    public ProductionSafetyEnforcer chaosGlobalProductionSafetyEnforcer(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return new ProductionSafetyEnforcer(environment, beanFactory);
    }

    /**
     * Servlet 应用中出现 chaos-gateway 或 chaos-web-reactive 时阻断启动。
     *
     * <p>chaos-gateway 与 chaos-web-reactive 只能运行在 WebFlux 上。业务服务与网关/响应式 starter 被同时引入时，
     * Spring Boot 优先选择 Servlet，WebFlux 鉴权、限流、租户过滤器会被静默跳过——这比启动失败更危险。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "chaos.diagnostics", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class WebStackCheckConfiguration {

        /**
         * 在所有单例创建完成后校验 Servlet 应用是否混入 WebFlux 专属模块。
         */
        @Bean
        SmartInitializingSingleton chaosWebStackVerifier(ConfigurableListableBeanFactory beanFactory) {
            return () -> {
                ClassLoader classLoader = beanFactory.getBeanClassLoader() != null
                        ? beanFactory.getBeanClassLoader()
                        : ChaosDiagnosticsAutoConfiguration.class.getClassLoader();
                if (ClassUtils.isPresent(CHAOS_GATEWAY_MARKER, classLoader)) {
                    throw new ChaosDiagnosticException(mixedWebStackDiagnostic());
                }
                if (ClassUtils.isPresent(CHAOS_WEB_REACTIVE_MARKER, classLoader)) {
                    throw new ChaosDiagnosticException(servletWithWebReactiveDiagnostic());
                }
            };
        }
    }

    /**
     * WebFlux（网关或响应式服务）应用中出现 Servlet 专属的 chaos-web 时阻断启动。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    @ConditionalOnProperty(prefix = "chaos.diagnostics", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class ReactiveWebStackCheckConfiguration {

        /**
         * 在所有单例创建完成后校验 WebFlux 应用是否混入 Servlet 专属模块。
         */
        @Bean
        SmartInitializingSingleton chaosReactiveWebStackVerifier(ConfigurableListableBeanFactory beanFactory) {
            return () -> {
                ClassLoader classLoader = beanFactory.getBeanClassLoader() != null
                        ? beanFactory.getBeanClassLoader()
                        : ChaosDiagnosticsAutoConfiguration.class.getClassLoader();
                if (ClassUtils.isPresent(CHAOS_WEB_MARKER, classLoader)) {
                    throw new ChaosDiagnosticException(reactiveWithServletWebDiagnostic());
                }
            };
        }
    }

    /**
     * Actuator 健康检查扩展。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class HealthConfiguration {

        /**
         * 清理默认关闭但已在更早阶段完成自动装配的低价值健康指标。
         */
        @Bean
        static BeanPostProcessor chaosHealthContributorFilter(Environment environment) {
            return new ChaosHealthContributorPostProcessor(environment);
        }

        /**
         * 注册 {@code chaosRuntime} 健康组件，按 Spring Boot 的健康详情策略返回运行配置。
         */
        @Bean
        @ConditionalOnMissingBean
        ChaosRuntimeHealthIndicator chaosRuntimeHealthIndicator(
                ChaosFeatureReporter reporter,
                ApplicationContext applicationContext,
                ObjectProvider<BuildProperties> buildProperties) {
            return new ChaosRuntimeHealthIndicator(
                    reporter, applicationContext, buildProperties.getIfAvailable(), Clock.systemUTC());
        }
    }

    /**
     * Servlet 应用混入 chaos-gateway 时的诊断信息。
     */
    static ChaosDiagnostic mixedWebStackDiagnostic() {
        return new ChaosDiagnostic(
                "当前是 Servlet 应用，但类路径中存在只能运行在 WebFlux 上的 chaos-gateway",
                List.of(
                        "通常是同时引入了 chaos-gateway-starter 与 chaos-web-service-starter / chaos-web-starter（或 spring-boot-starter-webmvc）",
                        "两者同时存在时 Spring Boot 选择 Servlet，网关的鉴权、限流、租户过滤器不会生效"),
                List.of(
                        "网关服务：移除 chaos-web-service-starter、chaos-web-starter 和 spring-boot-starter-webmvc，只保留 chaos-gateway-starter",
                        "业务服务：移除 chaos-gateway-starter / chaos-gateway 依赖",
                        "确实需要两者共存（例如测试）：设置 chaos.diagnostics.enabled=false"));
    }

    /**
     * Servlet 应用混入 chaos-web-reactive 时的诊断信息。
     */
    static ChaosDiagnostic servletWithWebReactiveDiagnostic() {
        return new ChaosDiagnostic(
                "当前是 Servlet 应用，但类路径中存在只能运行在 WebFlux 上的 chaos-web-reactive",
                List.of(
                        "通常是同时引入了 chaos-web-reactive（或 chaos-cloud-reactive-starter）与 chaos-web-service-starter / chaos-web-starter",
                        "两者同时存在时 Spring Boot 优先选择 Servlet，响应式 WebFilter、鉴权、限流与统一异常处理不会生效"),
                List.of(
                        "响应式服务：移除 chaos-web-service-starter、chaos-web-starter 和 spring-boot-starter-webmvc",
                        "Servlet 业务服务：移除 chaos-web-reactive / chaos-cloud-reactive-starter 依赖",
                        "确实需要两者共存（例如测试）：设置 chaos.diagnostics.enabled=false"));
    }

    /**
     * WebFlux 应用混入 chaos-web 时的诊断信息。
     */
    static ChaosDiagnostic reactiveWithServletWebDiagnostic() {
        return new ChaosDiagnostic(
                "当前是响应式（WebFlux）应用，但类路径中存在只能运行在 Servlet 上的 chaos-web",
                List.of(
                        "通常是网关或响应式服务误引入了 chaos-web-starter / chaos-web-service-starter",
                        "WebFlux 运行栈中 Servlet Filter 与 HandlerInterceptor（TraceFilter、RateLimitInterceptor、GlobalExceptionHandler）均不会生效"),
                List.of(
                        "网关服务：移除 chaos-web-starter / chaos-web-service-starter，只保留 chaos-gateway-starter",
                        "响应式业务服务：移除 chaos-web-starter / chaos-web-service-starter，使用 chaos-web-reactive",
                        "确实需要两者共存（例如测试）：设置 chaos.diagnostics.enabled=false"));
    }
}
