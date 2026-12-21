package com.chaos.autoconfigure.mybatis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusProperties;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusPropertiesCustomizer;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.mybatis.audit.AuditorProvider;
import com.chaos.mybatis.audit.LoginUserAuditorProvider;
import com.chaos.mybatis.audit.RequestContextAuditorProvider;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.crypto.BlindIndexMybatisInterceptor;
import com.chaos.mybatis.crypto.FieldEncryptor;
import com.chaos.mybatis.crypto.FieldEncryptors;
import com.chaos.mybatis.crypto.FieldReencryptionService;
import com.chaos.mybatis.datascope.DataScopeProvider;
import com.chaos.mybatis.datascope.StandardDataScopeProvider;
import com.chaos.mybatis.datasource.ChaosDynamicRoutingDataSource;
import com.chaos.mybatis.datasource.TenantDataSourceProvider;
import com.chaos.mybatis.tenant.TenantColumnGuardInnerInterceptor;
import com.chaos.mybatis.tenant.TenantIdProvider;
import com.chaos.security.api.auth.LoginUserProvider;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import net.sf.jsqlparser.expression.StringValue;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;

/**
 * MyBatis 自动装配测试。
 */
class ChaosMybatisAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosMybatisAutoConfiguration.class));

    /**
     * MyBatis 后注册的插件包在外层。变更记录拦截器查询旧值时调用的是内层执行器，必须排在 MyBatis Plus 拦截器之后，
     * 这条查询才会带上租户条件和数据权限。
     */
    @Test
    void dataChangeInterceptorShouldWrapMybatisPlusInterceptor() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            java.util.List<Class<?>> order = context.getBeanProvider(org.apache.ibatis.plugin.Interceptor.class)
                    .orderedStream().<Class<?>>map(Object::getClass).toList();
            assertThat(order).contains(MybatisPlusInterceptor.class, com.chaos.mybatis.change.DataChangeInterceptor.class);
            assertThat(order.indexOf(com.chaos.mybatis.change.DataChangeInterceptor.class))
                    .isGreaterThan(order.indexOf(MybatisPlusInterceptor.class));
        });
    }

    @Test
    void applicationAndMybatisShareDefaultGenerator() {
        contextRunner.withPropertyValues("chaos.mybatis.id-generator.worker-id=7",
                "chaos.mybatis.id-generator.datacenter-id=3").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(com.chaos.core.id.IdGenerator.class);
            assertThat(context.getBean(com.chaos.core.id.IdGenerator.class))
                    .isSameAs(context.getBean(IdentifierGenerator.class));
        });
    }

    @Test
    void customApplicationStrategyAlsoDrivesMybatis() {
        contextRunner.withBean(com.chaos.core.id.IdGenerator.class, () -> () -> 123456L)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(IdentifierGenerator.class);
                    assertThat(context.getBean(IdentifierGenerator.class).nextId(null)).isEqualTo(123456L);
                });
    }

    @Test
    void legacyCustomMybatisStrategyAlsoDrivesApplicationIds() {
        contextRunner.withUserConfiguration(CustomIdentifierGeneratorConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(com.chaos.core.id.IdGenerator.class);
                    assertThat(context.getBean(com.chaos.core.id.IdGenerator.class).nextId()).isEqualTo(42L);
                });
    }

    /**
     * 存在登录用户 SPI 时操作人取自登录用户；否则回退到 RequestContext。持久层不直接依赖 chaos-security。
     */
    @Test
    void auditorShouldComeFromLoginUserProviderWhenPresent() {
        contextRunner.run(context -> assertThat(context.getBean(AuditorProvider.class))
                .isInstanceOf(RequestContextAuditorProvider.class));
        contextRunner.withBean(LoginUserProvider.class, () -> Optional::empty)
                .run(context -> assertThat(context.getBean(AuditorProvider.class))
                        .isInstanceOf(LoginUserAuditorProvider.class));
    }

    /**
     * 默认缺失租户策略应拒绝，避免直连后端时误放行。
     */
    @Test
    void missingTenantShouldDenyByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosMybatisProperties.class);
            assertThat(context.getBean(ChaosMybatisProperties.class)
                    .getTenant()
                    .getMissingTenantBehavior())
                    .isEqualTo(ChaosMybatisProperties.MissingTenantBehavior.DENY);
            assertThat(context.getBean(ChaosMybatisProperties.class).getDbType()).isEqualTo(DbType.MYSQL);
            assertThat(context.getBean(ChaosMybatisProperties.class)
                    .getDataScope()
                    .getEmptyConditionBehavior())
                    .isEqualTo(ChaosMybatisProperties.EmptyConditionBehavior.DENY);
            assertThat(context).hasSingleBean(IdentifierGenerator.class);
            assertThat(context.getBean(IdentifierGenerator.class)).isInstanceOf(DefaultIdentifierGenerator.class);
            TenantLineInnerInterceptor tenantInterceptor = tenantInterceptor(context.getBean(MybatisPlusInterceptor.class));
            assertThatThrownBy(() -> tenantInterceptor.getTenantLineHandler().getTenantId())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Missing tenant id");
        });
    }

    /**
     * 数据库类型和缺失租户策略应支持配置覆盖。
     */
    @Test
    void shouldBindDbTypeAndMissingTenantBehavior() {
        contextRunner.withPropertyValues(
                        "chaos.mybatis.db-type=postgresql",
                        "chaos.mybatis.tenant.missing-tenant-behavior=ignore"
                )
                .run(context -> {
                    ChaosMybatisProperties properties = context.getBean(ChaosMybatisProperties.class);

                    assertThat(properties.getDbType()).isEqualTo(DbType.POSTGRE_SQL);
                    assertThat(properties.getTenant().getMissingTenantBehavior())
                            .isEqualTo(ChaosMybatisProperties.MissingTenantBehavior.IGNORE);
                    TenantLineInnerInterceptor tenantInterceptor =
                            tenantInterceptor(context.getBean(MybatisPlusInterceptor.class));
                    assertThat(tenantInterceptor.getTenantLineHandler().ignoreTable("orders")).isTrue();
                    assertThat(tenantInterceptor.getTenantLineHandler().getTenantId())
                            .isInstanceOfSatisfying(StringValue.class,
                                    expression -> assertThat(expression.getValue()).isEmpty());
                });
    }

    /**
     * 嵌套配置和关键枚举被设置为 null 时应恢复安全默认值。
     */
    @Test
    void shouldRestoreDefaultPropertiesWhenSetToNull() {
        ChaosMybatisProperties properties = new ChaosMybatisProperties();

        properties.setDbType(null);
        properties.setTenant(null);
        properties.setDataScope(null);
        properties.setIdGenerator(null);
        properties.getTenant().setMissingTenantBehavior(null);
        properties.getDataScope().setEmptyConditionBehavior(null);
        properties.getDataScope().setStandardProvider(null);

        assertThat(properties.getDbType()).isEqualTo(DbType.MYSQL);
        assertThat(properties.getTenant()).isNotNull();
        assertThat(properties.getTenant().getMissingTenantBehavior())
                .isEqualTo(ChaosMybatisProperties.MissingTenantBehavior.DENY);
        assertThat(properties.getDataScope()).isNotNull();
        assertThat(properties.getDataScope().getEmptyConditionBehavior())
                .isEqualTo(ChaosMybatisProperties.EmptyConditionBehavior.DENY);
        assertThat(properties.getDataScope().getStandardProvider()).isNotNull();
        assertThat(properties.getIdGenerator()).isNotNull();
    }

    /**
     * 手工指定雪花 worker 和 datacenter 时必须成对配置。
     */
    @Test
    void shouldRejectPartialIdGeneratorConfig() {
        contextRunner.withPropertyValues("chaos.mybatis.id-generator.worker-id=1")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                            .hasMessageContaining("worker-id and datacenter-id must be configured together");
                });
    }

    /**
     * 业务自定义 IdentifierGenerator 时应优先使用业务 Bean。
     */
    @Test
    void shouldBackOffWhenIdentifierGeneratorExists() {
        contextRunner.withUserConfiguration(CustomIdentifierGeneratorConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(IdentifierGenerator.class);
                    assertThat(context.getBean(IdentifierGenerator.class).nextId(new Object())).isEqualTo(42L);
                });
    }

    /**
     * 未显式指定全局主键策略时默认使用 ASSIGN_ID。
     */
    @Test
    void shouldCustomizeDefaultIdType() {
        contextRunner.run(context -> {
            MybatisPlusPropertiesCustomizer customizer = context.getBean(MybatisPlusPropertiesCustomizer.class);

            MybatisPlusProperties emptyProperties = new MybatisPlusProperties();
            emptyProperties.setGlobalConfig(null);
            customizer.customize(emptyProperties);
            assertThat(emptyProperties.getGlobalConfig().getDbConfig().getIdType()).isEqualTo(IdType.ASSIGN_ID);

            MybatisPlusProperties explicitProperties = new MybatisPlusProperties();
            explicitProperties.setGlobalConfig(new GlobalConfig()
                    .setDbConfig(new GlobalConfig.DbConfig().setIdType(IdType.AUTO)));
            customizer.customize(explicitProperties);
            assertThat(explicitProperties.getGlobalConfig().getDbConfig().getIdType()).isEqualTo(IdType.AUTO);
        });
    }

    /**
     * 分页插件默认限制单页最大条数，并注册乐观锁插件和审计填充。
     */
    @Test
    void shouldLimitPageSizeAndRegisterOptimisticLock() {
        contextRunner.run(context -> {
            MybatisPlusInterceptor interceptor = context.getBean(MybatisPlusInterceptor.class);
            assertThat(interceptor.getInterceptors())
                    .filteredOn(PaginationInnerInterceptor.class::isInstance)
                    .singleElement()
                    .extracting(inner -> ((PaginationInnerInterceptor) inner).getMaxLimit())
                    .isEqualTo(500L);
            assertThat(interceptor.getInterceptors()).hasAtLeastOneElementOfType(OptimisticLockerInnerInterceptor.class);
            assertThat(interceptor.getInterceptors())
                    .hasAtLeastOneElementOfType(TenantColumnGuardInnerInterceptor.class);
            assertThat(context).hasSingleBean(MetaObjectHandler.class);
        });
    }

    /**
     * 生产环境字段加密配置检查：明文兜底仍开启、盲索引密钥与数据密钥相同都会报告；放行名称可逐项放行。
     */
    @Test
    void shouldReportUnsafeEncryptionSettingsInProduction() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        ChaosMybatisProperties.Encryption encryption = new ChaosMybatisProperties.Encryption();
        encryption.setEnabled(true);
        encryption.setPlaintextFallback(true);
        encryption.getKeys().put("k1", key);
        encryption.setBlindIndexKey(key);

        assertThat(ChaosMybatisAutoConfiguration.encryptionViolations(new MockEnvironment(), encryption))
                .hasSize(2)
                .anySatisfy(item -> assertThat(item).contains("plaintext-fallback"))
                .anySatisfy(item -> assertThat(item).contains("blind-index-key"));
        MockEnvironment allowed = new MockEnvironment().withProperty(
                "chaos.production-safety.allowed-unsafe-defaults",
                "mybatis-encryption-plaintext-fallback,mybatis-encryption-shared-blind-index-key");
        assertThat(ChaosMybatisAutoConfiguration.encryptionViolations(allowed, encryption)).isEmpty();

        encryption.setPlaintextFallback(false);
        encryption.setBlindIndexKey(Base64.getEncoder().encodeToString(new byte[]{
                1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
                17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32}));
        assertThat(ChaosMybatisAutoConfiguration.encryptionViolations(new MockEnvironment(), encryption)).isEmpty();
    }

    /**
     * 分页上限可以通过配置调整，乐观锁插件始终注册（只作用于标注 @Version 的字段）。
     */
    @Test
    void shouldBindPaginationPropertiesAndAlwaysRegisterOptimisticLock() {
        contextRunner.withPropertyValues("chaos.mybatis.pagination.max-limit=100")
                .run(context -> {
                    MybatisPlusInterceptor interceptor = context.getBean(MybatisPlusInterceptor.class);
                    assertThat(interceptor.getInterceptors())
                            .filteredOn(PaginationInnerInterceptor.class::isInstance)
                            .singleElement()
                            .extracting(inner -> ((PaginationInnerInterceptor) inner).getMaxLimit())
                            .isEqualTo(100L);
                    assertThat(interceptor.getInterceptors())
                            .hasAtLeastOneElementOfType(OptimisticLockerInnerInterceptor.class);
                });
    }

    /**
     * 默认租户 ID 提供者应注册。
     */
    @Test
    void shouldRegisterTenantIdProvider() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(TenantIdProvider.class));
    }

    /**
     * 生产模式发现空数据权限提供者时默认阻断启动（与 ProductionSafety fail-fast 保持一致）。
     */
    @Test
    void shouldRejectNoopDataScopeProviderInProductionMode() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.mybatis.id-generator.worker-id=1",
                        "chaos.mybatis.id-generator.datacenter-id=1")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasMessageContaining("NoopDataScopeProvider");
                });
    }

    /**
     * 开启内置 StandardDataScopeProvider 时应替代默认 NoopDataScopeProvider 并通过生产安全检查。
     */
    @Test
    void shouldRegisterStandardDataScopeProviderWhenEnabledAndPassProductionMode() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.mybatis.data-scope.standard-provider.enabled=true",
                        "chaos.mybatis.data-scope.standard-provider.self-column=owner_id",
                        "chaos.mybatis.id-generator.worker-id=1",
                        "chaos.mybatis.id-generator.datacenter-id=1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DataScopeProvider.class);
                    assertThat(context.getBean(DataScopeProvider.class)).isInstanceOf(StandardDataScopeProvider.class);
                });
    }

    /**
     * 关闭 fail-fast 后只告警，不阻断启动。
     */
    @Test
    void shouldOnlyWarnAboutNoopDataScopeProviderWhenFailFastDisabled() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.fail-fast=false")
                .run(context -> assertThat(context).hasNotFailed());
    }

    /**
     * 生产模式关闭数据权限并显式配置雪花节点后允许保留默认空提供者。
     */
    @Test
    void shouldAllowNoopDataScopeProviderWhenDataScopeIsDisabledInProductionMode() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.mybatis.data-scope.enabled=false",
                        "chaos.mybatis.id-generator.worker-id=1",
                        "chaos.mybatis.id-generator.datacenter-id=1"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ChaosMybatisProperties.class);
                    assertThat(context.getBean(ChaosMybatisProperties.class)
                            .getDataScope()
                            .isEnabled())
                            .isFalse();
                });
    }

    /**
     * 生产模式未配置雪花节点号时默认阻断启动，避免多容器节点号碰撞。
     */
    @Test
    void shouldRejectAutoAssignedSnowflakeIdGeneratorInProductionMode() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.mybatis.data-scope.enabled=false")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasMessageContaining("SnowflakeIdGenerator");
                });
    }

    private TenantLineInnerInterceptor tenantInterceptor(MybatisPlusInterceptor interceptor) {
        return interceptor.getInterceptors().stream()
                .filter(TenantLineInnerInterceptor.class::isInstance)
                .map(TenantLineInnerInterceptor.class::cast)
                .findFirst()
                .orElseThrow();
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomIdentifierGeneratorConfiguration {

        @Bean
        IdentifierGenerator customIdentifierGenerator() {
            return entity -> 42L;
        }
    }

    @Test
    void fieldEncryptorBlindIndexInterceptorAndReencryptionServiceShouldBeInstalledWhenEnabled() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:auto_crypto_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        contextRunner
                .withBean("dataSource", DataSource.class, () -> dataSource)
                .withPropertyValues(
                        "chaos.mybatis.encryption.enabled=true",
                        "chaos.mybatis.encryption.primary-key-id=k1",
                        "chaos.mybatis.encryption.keys.k1=" + key,
                        "chaos.mybatis.encryption.blind-index-key=" + key)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    FieldEncryptor encryptor = context.getBean(FieldEncryptor.class);
                    assertThat(FieldEncryptors.current()).isSameAs(encryptor);
                    assertThat(encryptor.decrypt(encryptor.encrypt("x"))).isEqualTo("x");
                    assertThat(context).hasSingleBean(BlindIndexMybatisInterceptor.class);
                    assertThat(context).hasSingleBean(FieldReencryptionService.class);
                });
    }

    @Test
    void shouldWrapDataSourceWithDynamicTenantRouterWhenRoutingEnabled() {
        DataSource primary = new DriverManagerDataSource(
                "jdbc:h2:mem:auto_route_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        contextRunner
                .withBean("dataSource", DataSource.class, () -> primary)
                .withBean(TenantDataSourceProvider.class, () -> tenantId -> Optional.empty())
                .withPropertyValues(
                        "chaos.mybatis.tenant.routing-enabled=true",
                        "chaos.mybatis.tenant.schema-prefix=tenant_")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean("dataSource", DataSource.class))
                            .isInstanceOf(ChaosDynamicRoutingDataSource.class);
                });
    }

    @Test
    void invalidEncryptionKeyShouldFailStartupWithDiagnostic() {
        contextRunner.withPropertyValues(
                        "chaos.mybatis.encryption.enabled=true",
                        "chaos.mybatis.encryption.primary-key-id=k1",
                        "chaos.mybatis.encryption.keys.k1=dG9vLXNob3J0")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("openssl rand -base64 32"));
    }

    @Test
    void shouldRejectEnablingBothTenantRoutingAndReadWriteSplitting() {
        contextRunner.withPropertyValues(
                        "chaos.mybatis.tenant.routing-enabled=true",
                        "chaos.mybatis.read-write.enabled=true",
                        "chaos.mybatis.read-write.replicas[0].url=jdbc:h2:mem:rw_replica;DB_CLOSE_DELAY=-1")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("routing-enabled")
                        .hasMessageContaining("read-write"));
    }

    @Test
    void shouldRejectReadWriteSplittingWithEmptyReplicasOrInvalidPoolSize() {
        contextRunner.withPropertyValues("chaos.mybatis.read-write.enabled=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.mybatis.read-write.replicas"));

        contextRunner
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration.class))
                .withPropertyValues(
                        "chaos.mybatis.read-write.replicas[0].url=jdbc:h2:mem:rw_invalid;DB_CLOSE_DELAY=-1",
                        "chaos.mybatis.read-write.replicas[0].maximum-pool-size=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldSupportSingleNodeIdAndRejectOverflowOrConflict() {
        contextRunner
                .withPropertyValues(
                        "chaos.mybatis.id-generator.node-id=65",
                        "chaos.mybatis.id-generator.max-node-id=1022")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    com.chaos.mybatis.id.SnowflakeIdGenerator generator =
                            context.getBean(com.chaos.mybatis.id.SnowflakeIdGenerator.class);
                    assertThat(generator.isAutoAssignedNode()).isFalse();
                    assertThat(generator.nextId()).isPositive();
                });

        contextRunner
                .withPropertyValues(
                        "chaos.mybatis.id-generator.node-id=1023",
                        "chaos.mybatis.id-generator.max-node-id=1022")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("0..1022"));

        contextRunner
                .withPropertyValues(
                        "chaos.mybatis.id-generator.node-id=10",
                        "chaos.mybatis.id-generator.worker-id=1",
                        "chaos.mybatis.id-generator.datacenter-id=1")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("node-id"));

        contextRunner
                .withPropertyValues(
                        "chaos.mybatis.id-generator.node-id=10",
                        "chaos.mybatis.id-generator.node-allocation=REDIS")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("REDIS"));
    }

    @Test
    void shouldRequireExplicitProdEnvPropertyWhenConfigured() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "chaos.mybatis.id-generator.node-id=2",
                        "chaos.mybatis.id-generator.required-prod-env-property=APP_SNOWFLAKE_NODE_ID")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("APP_SNOWFLAKE_NODE_ID"));

        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "chaos.mybatis.data-scope.enabled=false",
                        "APP_SNOWFLAKE_NODE_ID=2",
                        "chaos.mybatis.id-generator.node-id=2",
                        "chaos.mybatis.id-generator.required-prod-env-property=APP_SNOWFLAKE_NODE_ID")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(com.chaos.mybatis.id.SnowflakeIdGenerator.class);
                });
    }
}
