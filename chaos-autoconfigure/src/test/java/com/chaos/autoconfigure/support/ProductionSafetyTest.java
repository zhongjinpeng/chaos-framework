package com.chaos.autoconfigure.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 生产安全检查测试。
 */
class ProductionSafetyTest {

    private final ApplicationContextRunner enforcerRunner = new ApplicationContextRunner()
            .withUserConfiguration(EnforcerConfiguration.class, ProxiedUnsafeConfiguration.class);

    private final ApplicationContextRunner staticCheckRunner = new ApplicationContextRunner()
            .withUserConfiguration(StaticCheckConfiguration.class);

    /**
     * 非生产模式不检查。
     */
    @Test
    void shouldIgnoreNonProductionEnvironment() {
        enforcerRunner.run(context -> assertThat(context).hasNotFailed());
    }

    /**
     * 生产模式默认 fail-fast，且能识别被 CGLIB 代理的用户配置类上的 @UnsafeForProduction。
     */
    @Test
    void shouldFailFastForProxiedConfigurationInProduction() {
        enforcerRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("unsafe-sample"));
    }

    /**
     * 失败信息使用"问题 / 原因 / 怎么修"格式，并指出注册危险实现的 Bean 名称。
     */
    @Test
    void failureMessageShouldBeActionableAndNameTheBean() {
        enforcerRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageStartingWith("问题：生产安全检查未通过")
                        .hasMessageContaining("（Bean：unsafeSample）")
                        .hasMessageContaining("chaos-redis-starter")
                        .hasMessageContaining("chaos.production-safety.fail-fast=false"));
    }

    /**
     * prd profile 默认也视为生产环境。
     */
    @Test
    void shouldTreatPrdProfileAsProduction() {
        enforcerRunner.withPropertyValues("spring.profiles.active=prd")
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 关闭 fail-fast 时只告警。
     */
    @Test
    void shouldOnlyWarnWhenFailFastDisabled() {
        enforcerRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.fail-fast=false")
                .run(context -> assertThat(context).hasNotFailed());
    }

    /**
     * 迁移期逃生开关可以放行。
     */
    @Test
    void shouldAllowUnsafeDefaultsWhenExplicitlyEnabled() {
        enforcerRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.allow-unsafe-defaults=true")
                .run(context -> assertThat(context).hasNotFailed());
    }

    /**
     * 历史方法 warnUnsafeDefaultBeans 同样遵循 fail-fast。
     */
    @Test
    void legacyWarnMethodShouldFollowFailFast() {
        staticCheckRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed());
        staticCheckRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.enabled=false")
                .run(context -> assertThat(context).hasNotFailed());
    }

    static class UnsafeSample {
    }

    @Configuration(proxyBeanMethods = false)
    static class EnforcerConfiguration {

        @Bean
        SmartInitializingSingleton productionSafetyEnforcer(
                Environment environment,
                ConfigurableListableBeanFactory beanFactory) {
            return new ProductionSafetyEnforcer(environment, beanFactory);
        }
    }

    /**
     * 默认 proxyBeanMethods=true，会生成 CGLIB 代理子类。
     */
    @Configuration
    static class ProxiedUnsafeConfiguration {

        @Bean
        @UnsafeForProduction(value = UnsafeSample.class, message = "unsafe-sample")
        UnsafeSample unsafeSample() {
            return new UnsafeSample();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class StaticCheckConfiguration {

        @Bean
        UnsafeSample unsafeSample() {
            return new UnsafeSample();
        }

        @Bean
        SmartInitializingSingleton checker(Environment environment, ConfigurableListableBeanFactory beanFactory) {
            return () -> ProductionSafety.warnUnsafeDefaultBeans(
                    environment,
                    beanFactory,
                    Map.of(UnsafeSample.class.getName(), "unsafe-static")
            );
        }
    }

    /**
     * 生产模式下点名的危险开关直接判违规（不只是放任或告警），每一项都可以具名放行。
     */
    @Test
    void unsafeSwitchesAreViolationsInProductionUnlessAllowedByName() {
        org.springframework.mock.env.MockEnvironment production = new org.springframework.mock.env.MockEnvironment()
                .withProperty("chaos.production-safety.production-mode", "true")
                .withProperty("chaos.mybatis.tenant.missing-tenant-behavior", "ignore")
                .withProperty("chaos.mybatis.data-scope.empty-condition-behavior", "IGNORE")
                .withProperty("chaos.mybatis.tenant.enabled", "false")
                .withProperty("chaos.tenant.fail-closed", "false")
                .withProperty("chaos.security.token.jwt.revocation-fail-open", "true")
                .withProperty("chaos.redis.tenant-isolation-enabled", "false");

        assertThat(ProductionSafety.unsafeSwitchViolations(production)).hasSize(6)
                .anyMatch(violation -> violation.contains("mybatis-missing-tenant-ignore"))
                .anyMatch(violation -> violation.contains("tenant-fail-open"))
                .anyMatch(violation -> violation.contains("jwt-revocation-fail-open"));

        production.setProperty("chaos.production-safety.allowed-unsafe-defaults",
                "mybatis-tenant-disabled,redis-tenant-isolation-disabled");
        assertThat(ProductionSafety.unsafeSwitchViolations(production)).hasSize(4)
                .noneMatch(violation -> violation.contains("mybatis-tenant-disabled"));

        org.springframework.mock.env.MockEnvironment development = new org.springframework.mock.env.MockEnvironment()
                .withProperty("chaos.tenant.fail-closed", "false");
        development.setActiveProfiles("dev");
        assertThat(ProductionSafety.unsafeSwitchViolations(development)).isEmpty();
    }

    /**
     * 危险开关经由 ProductionSafetyEnforcer 阻止生产启动。
     */
    @Test
    void enforcerBlocksStartupOnUnsafeSwitch() {
        new ApplicationContextRunner().withUserConfiguration(EnforcerConfiguration.class)
                .withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.tenant.fail-closed=false")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("tenant-fail-open"));
    }

    /**
     * 没人登记过的 profile 名（online、release）按生产对待；显式的开发 profile 不是生产；
     * 完全没有 profile 时默认不按生产（启动时告警），打开 require-explicit-environment 后按生产。
     */
    @Test
    void unrecognizedProfilesAreProductionAndUnmarkedEnvironmentIsConfigurable() {
        org.springframework.mock.env.MockEnvironment online = new org.springframework.mock.env.MockEnvironment();
        online.setActiveProfiles("online");
        org.springframework.mock.env.MockEnvironment dev = new org.springframework.mock.env.MockEnvironment();
        dev.setActiveProfiles("dev");
        org.springframework.mock.env.MockEnvironment custom = new org.springframework.mock.env.MockEnvironment()
                .withProperty("chaos.production-safety.non-production-profiles", "sandbox");
        custom.setActiveProfiles("sandbox");
        org.springframework.mock.env.MockEnvironment unmarked = new org.springframework.mock.env.MockEnvironment();
        org.springframework.mock.env.MockEnvironment strict = new org.springframework.mock.env.MockEnvironment()
                .withProperty("chaos.production-safety.require-explicit-environment", "true");

        assertThat(ProductionSafety.isProductionEnvironment(online)).isTrue();
        assertThat(ProductionSafety.isProductionEnvironment(dev)).isFalse();
        assertThat(ProductionSafety.isProductionEnvironment(custom)).isFalse();
        assertThat(ProductionSafety.isProductionEnvironment(unmarked)).isFalse();
        assertThat(ProductionSafety.isUnmarkedEnvironment(unmarked)).isTrue();
        assertThat(ProductionSafety.isProductionEnvironment(strict)).isTrue();
    }
}
