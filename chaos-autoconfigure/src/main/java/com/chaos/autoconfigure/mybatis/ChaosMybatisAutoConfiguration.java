package com.chaos.autoconfigure.mybatis;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.autoconfigure.IdentifierGeneratorAutoConfiguration;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusPropertiesCustomizer;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.id.IdGenerator;
import com.chaos.core.id.SnowflakeNodeAllocator;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.mybatis.audit.AuditorProvider;
import com.chaos.mybatis.audit.ChaosMetaObjectHandler;
import com.chaos.mybatis.audit.LoginUserAuditorProvider;
import com.chaos.mybatis.change.DataChangeInterceptor;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.crypto.BlindIndexMybatisInterceptor;
import com.chaos.mybatis.crypto.EncryptedStringTypeHandler;
import com.chaos.mybatis.crypto.FieldEncryptor;
import com.chaos.mybatis.crypto.FieldEncryptors;
import com.chaos.mybatis.crypto.FieldReencryptionService;
import com.chaos.mybatis.datascope.ChaosDataPermissionHandler;
import com.chaos.mybatis.datascope.DataScopeProvider;
import com.chaos.mybatis.datascope.NoopDataScopeProvider;
import com.chaos.mybatis.datascope.StandardDataScopeProvider;
import com.chaos.mybatis.datasource.ChaosDynamicRoutingDataSource;
import com.chaos.mybatis.datasource.DataSourceRouteAdvisor;
import com.chaos.mybatis.datasource.DefaultTenantSchemaSwitcher;
import com.chaos.mybatis.datasource.RoundRobinDataSource;
import com.chaos.mybatis.datasource.TenantDataSourceProvider;
import com.chaos.mybatis.datasource.TenantRouteResolver;
import com.chaos.mybatis.datasource.TenantSchemaSwitcher;
import com.chaos.mybatis.id.MybatisIdentifierGeneratorAdapter;
import com.chaos.mybatis.id.SnowflakeIdGenerator;
import com.chaos.mybatis.observability.RequestTimingMybatisInterceptor;
import com.chaos.mybatis.observability.SlowSqlMybatisInterceptor;
import com.chaos.mybatis.tenant.ChaosTenantLineHandler;
import com.chaos.mybatis.tenant.TenantColumnGuardInnerInterceptor;
import com.chaos.mybatis.tenant.TenantIgnoredTableInspector;
import com.chaos.mybatis.tenant.RequestContextTenantIdProvider;
import com.chaos.mybatis.tenant.TenantIdProvider;
import com.chaos.security.api.auth.LoginUserProvider;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.sql.DataSource;
import org.apache.ibatis.plugin.Interceptor;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * MyBatis Plus starter 自动装配。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(before = {IdentifierGeneratorAutoConfiguration.class, MybatisPlusAutoConfiguration.class})
@ConditionalOnClass(value = MybatisPlusInterceptor.class, name = "com.chaos.mybatis.config.ChaosMybatisProperties")
@EnableConfigurationProperties(ChaosMybatisProperties.class)
public class ChaosMybatisAutoConfiguration {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(ChaosMybatisAutoConfiguration.class);

    static final String PLAINTEXT_FALLBACK_ALLOW_NAME = "mybatis-encryption-plaintext-fallback";

    static final String SHARED_BLIND_INDEX_KEY_ALLOW_NAME = "mybatis-encryption-shared-blind-index-key";

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<Environment> environmentProvider;

    /**
     * 注册 MyBatis 请求阶段耗时聚合插件。
     */
    @Bean
    @ConditionalOnMissingBean(name = "requestTimingMybatisInterceptor")
    public Interceptor requestTimingMybatisInterceptor(ChaosMybatisProperties properties) {
        return new RequestTimingMybatisInterceptor(resolveEffectiveDbType(properties).name());
    }

    /**
     * 注册慢 SQL 监控与指标上报插件。
     */
    @Bean
    @ConditionalOnMissingBean(name = "slowSqlMybatisInterceptor")
    @ConditionalOnProperty(prefix = "chaos.mybatis.slow-sql", name = "enabled", havingValue = "true", matchIfMissing = true)
    public Interceptor slowSqlMybatisInterceptor(
            ChaosMybatisProperties properties,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new SlowSqlMybatisInterceptor(
                properties.getSlowSql().getThreshold(), metricsProvider.getIfAvailable());
    }

    /**
     * 注册基于 {@code @DataSourceRoute} 的动态多数据源切面 Advisor。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {"org.springframework.aop.Advisor", "com.chaos.mybatis.datasource.DataSourceRouteAdvisor"})
    static class DynamicDataSourceRoutingConfiguration {

        @Bean
        @org.springframework.context.annotation.Role(org.springframework.beans.factory.config.BeanDefinition.ROLE_INFRASTRUCTURE)
        @ConditionalOnMissingBean(DataSourceRouteAdvisor.class)
        static DataSourceRouteAdvisor chaosDataSourceRouteAdvisor() {
            return new DataSourceRouteAdvisor();
        }
    }

    /**
     * 注册数据库字段加密器，并安装为 {@link EncryptedStringTypeHandler} 使用的全局实例。
     *
     * <p>密钥缺失或长度不对时启动失败，而不是等到第一次读写加密字段才报错。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.mybatis.encryption", name = "enabled", havingValue = "true")
    public FieldEncryptor fieldEncryptor(ChaosMybatisProperties properties) {
        ChaosMybatisProperties.Encryption encryption = properties.getEncryption();
        FieldEncryptor encryptor;
        try {
            Map<String, byte[]> keys = new LinkedHashMap<>();
            encryption.getKeys().forEach((keyId, key) -> keys.put(keyId, Base64.getDecoder().decode(key)));
            byte[] blindIndexKey = encryption.getBlindIndexKey() == null || encryption.getBlindIndexKey().isBlank()
                    ? null
                    : Base64.getDecoder().decode(encryption.getBlindIndexKey());
            encryptor = new FieldEncryptor(keys, encryption.getPrimaryKeyId(), blindIndexKey,
                    encryption.isPlaintextFallback());
        } catch (IllegalArgumentException ex) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "数据库字段加密配置无效：" + ex.getMessage(),
                    "chaos.mybatis.encryption.keys 必须是 Base64 编码的 32 字节密钥，primary-key-id 必须是其中一项，"
                            + "blind-index-key 至少 32 字节",
                    "用 openssl rand -base64 32 生成密钥，通过环境变量注入，例如 "
                            + "chaos.mybatis.encryption.keys.k1=${FIELD_KEY_K1} 与 chaos.mybatis.encryption.primary-key-id=k1"), ex);
        }
        FieldEncryptors.install(encryptor);
        return encryptor;
    }

    /**
     * 字段盲索引自动维护与存量冷数据重加密支持。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({BlindIndexMybatisInterceptor.class, FieldReencryptionService.class})
    @ConditionalOnProperty(prefix = "chaos.mybatis.encryption", name = "enabled", havingValue = "true")
    static class FieldEncryptionSupportConfiguration {

        @Bean
        @ConditionalOnMissingBean(BlindIndexMybatisInterceptor.class)
        public BlindIndexMybatisInterceptor blindIndexMybatisInterceptor(FieldEncryptor fieldEncryptor) {
            return new BlindIndexMybatisInterceptor(fieldEncryptor);
        }

        @Bean
        @ConditionalOnBean(DataSource.class)
        @ConditionalOnMissingBean(FieldReencryptionService.class)
        public FieldReencryptionService fieldReencryptionService(
                DataSource dataSource,
                FieldEncryptor fieldEncryptor) {
            return new FieldReencryptionService(dataSource, fieldEncryptor);
        }
    }

    /**
     * 注册数据变更记录拦截器：只在 {@code @OperationLog} 方法内、对 {@code @TrackChanges} 实体生效，其他时候直接放行。
     *
     * <p>必须排在 {@link MybatisPlusInterceptor} 之后注册：MyBatis 后注册的插件包在外层，它查询修改前的旧值时
     * 调用的是内层执行器，排在后面才能让这条查询也经过租户条件和数据权限，不会把其他租户的行记进操作日志。</p>
     */
    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    @ConditionalOnMissingBean
    public DataChangeInterceptor dataChangeInterceptor() {
        return new DataChangeInterceptor();
    }

    /**
     * 注册默认租户 ID 提供者。
     */
    @Bean
    @ConditionalOnMissingBean
    public TenantIdProvider tenantIdProvider() {
        return new RequestContextTenantIdProvider();
    }

    /**
     * 注册默认操作人提供者：读取 RequestContext。
     *
     * <p>存在 chaos-security-api 时由 {@link LoginUserAuditorConfiguration} 优先注册基于登录用户的实现。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public AuditorProvider auditorProvider() {
        return ChaosMetaObjectHandler.defaultAuditorProvider();
    }

    /**
     * 基于登录用户的操作人装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.chaos.security.api.auth.LoginUserProvider")
    static class LoginUserAuditorConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public AuditorProvider auditorProvider(ObjectProvider<LoginUserProvider> loginUserProvider) {
            AuditorProvider fallback = ChaosMetaObjectHandler.defaultAuditorProvider();
            LoginUserProvider provider = loginUserProvider.getIfAvailable();
            return provider == null ? fallback : new LoginUserAuditorProvider(provider, fallback);
        }
    }

    /**
     * 注册审计字段自动填充处理器。
     */
    @Bean
    @ConditionalOnMissingBean
    public MetaObjectHandler metaObjectHandler(
            ChaosMybatisProperties properties,
            ObjectProvider<AuditorProvider> auditorProvider,
            ObjectProvider<Clock> clockProvider) {
        ChaosMetaObjectHandler handler = new ChaosMetaObjectHandler(
                auditorProvider.getIfAvailable(ChaosMetaObjectHandler::defaultAuditorProvider),
                clockProvider.getIfAvailable(Clock::systemDefaultZone));
        handler.setPreserveInsertTime(properties.isPreserveInsertTime());
        return handler;
    }

    /**
     * 启动完成后检查“实体带租户列、却被忽略列表排除在多租户改写之外”的表并告警。
     *
     * <p>此时全部 Mapper 已初始化，MyBatis-Plus 的表元数据齐全。只告警不阻断：确实不需要隔离的全局表
     * （字典、地区）带租户列的情况极少，但存在。</p>
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosTenantIgnoredTableWarner")
    public SmartInitializingSingleton chaosTenantIgnoredTableWarner(ChaosMybatisProperties properties) {
        return () -> {
            List<String> tables = TenantIgnoredTableInspector.findIgnoredTenantTables(properties);
            if (!tables.isEmpty()) {
                LOG.warn("以下实体表声明了租户列 {}，却命中 chaos.mybatis.tenant.ignore-table-prefixes / ignore-tables，"
                                + "不会追加租户条件也不受写入防护，存在跨租户读写风险: {}。确认无需隔离可忽略本告警，"
                                + "否则请收窄忽略配置",
                        properties.getTenant().getColumn(), tables);
            }
        };
    }

    /**
     * 内置标准数据权限提供者装配（开启 {@code chaos.mybatis.data-scope.standard-provider.enabled=true} 时生效，
     * 嵌套配置先于外层默认 {@link NoopDataScopeProvider} 执行）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StandardDataScopeProvider.class)
    @ConditionalOnProperty(prefix = "chaos.mybatis.data-scope.standard-provider", name = "enabled", havingValue = "true")
    static class StandardDataScopeConfiguration {

        @Bean
        @ConditionalOnMissingBean(DataScopeProvider.class)
        public DataScopeProvider standardDataScopeProvider(ChaosMybatisProperties properties) {
            return new StandardDataScopeProvider(properties.getDataScope().getStandardProvider());
        }
    }

    /**
     * 注册默认空数据权限提供者。
     */
    @Bean
    @ConditionalOnMissingBean
    public DataScopeProvider dataScopeProvider() {
        return new NoopDataScopeProvider();
    }

    /**
     * 注册默认雪花 ID 生成器。
     */
    @Bean
    @ConditionalOnMissingBean({IdentifierGenerator.class, IdGenerator.class})
    public SnowflakeIdGenerator identifierGenerator(
            ChaosMybatisProperties properties,
            ObjectProvider<SnowflakeNodeAllocator> nodeAllocatorProvider,
            BeanFactory beanFactory,
            Environment environment) {
        ChaosMybatisProperties.IdGenerator idGenerator = properties.getIdGenerator();
        Long workerId = idGenerator.getWorkerId();
        Long datacenterId = idGenerator.getDatacenterId();
        Integer nodeId = idGenerator.getNodeId();
        if (nodeId != null && (workerId != null || datacenterId != null)) {
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "chaos.mybatis.id-generator.node-id 不能与 worker-id/datacenter-id 同时配置",
                    List.of("node-id 会按 5 位 worker-id 与 5 位 datacenter-id 自动拆分，两者同时配置会产生冲突"),
                    List.of("只配置 chaos.mybatis.id-generator.node-id（0..1023），或只成对配置 worker-id 与 datacenter-id")));
        }
        if ((workerId == null) != (datacenterId == null)) {
            throw partialIdGeneratorDiagnostic();
        }
        ChaosMybatisProperties.NodeAllocation mode = idGenerator.getNodeAllocation();
        if (nodeId != null) {
            if (mode == ChaosMybatisProperties.NodeAllocation.REDIS) {
                throw new ChaosDiagnosticException(new ChaosDiagnostic(
                        "chaos.mybatis.id-generator.node-allocation=REDIS 与显式 node-id 同时配置",
                        List.of("REDIS 模式由 Redis 租约分配节点，显式节点会被忽略，容易误以为生效"),
                        List.of("删除 node-id，或把 node-allocation 改为 STATIC/AUTO")));
            }
            int maxNodeId = idGenerator.getMaxNodeId();
            if (maxNodeId < 0 || maxNodeId > 1023) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "chaos.mybatis.id-generator.max-node-id 超出有效范围: " + maxNodeId,
                        "雪花节点上限必须在 0..1023 之间",
                        "将 chaos.mybatis.id-generator.max-node-id 设置为 0..1023 之间的整数"));
            }
            if (nodeId < 0 || nodeId > maxNodeId) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "雪花节点编号超出允许范围: " + nodeId,
                        "chaos.mybatis.id-generator.node-id 必须在 0.." + maxNodeId + " 之间",
                        "为当前实例分配 0.." + maxNodeId + " 范围内唯一的 node-id"));
            }
            String requiredProp = idGenerator.getRequiredProdEnvProperty();
            if (requiredProp != null
                    && !requiredProp.isBlank()
                    && isStrictProdEnvironment(environment)
                    && !environment.containsProperty(requiredProp)) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "生产实例必须显式设置雪花节点属性: " + requiredProp,
                        "当前处于生产环境且配置了 chaos.mybatis.id-generator.required-prod-env-property="
                                + requiredProp + "，但运行环境未提供该属性，防止多副本误用默认 node-id 导致主键冲突",
                        "为每个并行写入实例显式注入唯一的环境变量或属性 " + requiredProp));
            }
            return new SnowflakeIdGenerator(nodeId & 31, nodeId >> 5);
        }
        if (workerId != null) {
            if (mode == ChaosMybatisProperties.NodeAllocation.REDIS) {
                throw new ChaosDiagnosticException(new ChaosDiagnostic(
                        "chaos.mybatis.id-generator.node-allocation=REDIS 与显式 worker-id/datacenter-id 同时配置",
                        List.of("REDIS 模式由 Redis 租约分配节点，显式节点会被忽略，容易误以为生效"),
                        List.of("删除 worker-id/datacenter-id，或把 node-allocation 改为 STATIC/AUTO")));
            }
            return new SnowflakeIdGenerator(workerId, datacenterId);
        }
        if (mode == ChaosMybatisProperties.NodeAllocation.STATIC) {
            // STATIC 的含义是“节点由配置静态指定”。没配节点却静默退回按网卡 IP 推断，多副本会得到相同或不可预期的节点。
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "chaos.mybatis.id-generator.node-allocation=STATIC 但没有配置节点号",
                    List.of("STATIC 模式要求显式配置节点，未配置时此前会静默退回按本机网卡 IP 推断，多副本可能生成重复主键"),
                    List.of("配置 chaos.mybatis.id-generator.node-id（0..1023），或 worker-id 与 datacenter-id",
                            "无法为每个实例单独配置节点时改用 node-allocation=REDIS（需要 chaos-redis-starter）",
                            "本地开发可改回 node-allocation=AUTO")));
        }
        SnowflakeNodeAllocator allocator = nodeAllocatorProvider.getIfAvailable();
        if (allocator == null && RedisSnowflakeNodeAllocators.isPresent(getClass().getClassLoader())) {
            allocator = RedisSnowflakeNodeAllocators.create(beanFactory, idGenerator, environment);
        }
        if (allocator != null) {
            return new SnowflakeIdGenerator(allocator.allocate());
        }
        if (mode == ChaosMybatisProperties.NodeAllocation.REDIS) {
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "chaos.mybatis.id-generator.node-allocation=REDIS 但没有可用的 RedissonClient 或 SnowflakeNodeAllocator",
                    List.of("没有引入 chaos-redis-starter", "Redisson 未配置连接，RedissonClient Bean 不存在"),
                    List.of("引入 com.chaos:chaos-redis-starter 并配置 Redis 连接",
                            "或声明自定义 SnowflakeNodeAllocator Bean",
                            "或改用 node-allocation=STATIC 并为每个实例配置不同的 worker-id/datacenter-id")));
        }
        return new SnowflakeIdGenerator();
    }

    private static boolean isStrictProdEnvironment(Environment environment) {
        return ProductionSafety.isProductionEnvironment(environment)
                || environment.acceptsProfiles(Profiles.of("prod", "production", "prd"));
    }

    private static ChaosDiagnosticException partialIdGeneratorDiagnostic() {
        return new ChaosDiagnosticException(ChaosDiagnostic.of(
                "雪花 ID 生成器的 worker-id 与 datacenter-id 必须成对配置",
                "chaos.mybatis.id-generator.worker-id and datacenter-id must be configured together（当前仅配置了其中一项）",
                "同时配置 chaos.mybatis.id-generator.worker-id 与 chaos.mybatis.id-generator.datacenter-id（0..31），"
                        + "或将两者一并删除以使用 Redis 租约/自动分配"));
    }

    /**
     * 雪花租约节点健康检查：当租约失效暂停发号时向 Actuator 报告 {@code DOWN}，使负载均衡摘除故障副本。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class SnowflakeHealthConfiguration {

        @Bean
        @ConditionalOnBean(SnowflakeIdGenerator.class)
        @ConditionalOnMissingBean(name = "snowflakeLeaseHealthIndicator")
        org.springframework.boot.health.contributor.HealthIndicator snowflakeLeaseHealthIndicator(
                SnowflakeIdGenerator generator) {
            return () -> {
                if (!generator.isLeasedNode()) {
                    return org.springframework.boot.health.contributor.Health.up()
                            .withDetail("mode", generator.isAutoAssignedNode() ? "auto" : "static")
                            .build();
                }
                return generator.isLeaseHealthy()
                        ? org.springframework.boot.health.contributor.Health.up().withDetail("mode", "lease").build()
                        : org.springframework.boot.health.contributor.Health.down()
                                .withDetail("mode", "lease")
                                .withDetail("reason", "snowflake node lease lost")
                                .build();
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomIdAdapters {
        @Bean
        @ConditionalOnBean(IdGenerator.class)
        @ConditionalOnMissingBean(IdentifierGenerator.class)
        IdentifierGenerator mybatisIdentifierGeneratorAdapter(IdGenerator generator) {
            return new MybatisIdentifierGeneratorAdapter(generator);
        }

        @Bean
        @ConditionalOnBean(IdentifierGenerator.class)
        @ConditionalOnMissingBean(IdGenerator.class)
        IdGenerator applicationIdGeneratorAdapter(IdentifierGenerator generator) {
            return () -> generator.nextId(null).longValue();
        }
    }

    /**
     * 默认使用 MyBatis Plus ASSIGN_ID，让未显式指定主键策略的实体走雪花 ID。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosMybatisIdTypeCustomizer")
    public MybatisPlusPropertiesCustomizer chaosMybatisIdTypeCustomizer() {
        return properties -> {
            GlobalConfig globalConfig = properties.getGlobalConfig();
            if (globalConfig == null) {
                globalConfig = new GlobalConfig();
                properties.setGlobalConfig(globalConfig);
            }
            GlobalConfig.DbConfig dbConfig = globalConfig.getDbConfig();
            if (dbConfig == null) {
                dbConfig = new GlobalConfig.DbConfig();
                globalConfig.setDbConfig(dbConfig);
            }
            if (dbConfig.getIdType() == null) {
                dbConfig.setIdType(IdType.ASSIGN_ID);
            }
        };
    }

    /**
     * 生产环境禁止使用空数据权限提供者和自动推断节点的雪花 ID 生成器。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosMybatisProductionSafetyChecker")
    public SmartInitializingSingleton chaosMybatisProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory,
            ChaosMybatisProperties properties) {
        return () -> {
            if (!ProductionSafety.isProductionEnvironment(environment)) {
                return;
            }
            List<String> violations = new ArrayList<>();
            if (properties.getDataScope().isEnabled()) {
                String[] noopBeans = beanFactory.getBeanNamesForType(NoopDataScopeProvider.class, true, false);
                if (noopBeans.length > 0) {
                    violations.add(ProductionSafety.withBeanNames(
                            "chaos-mybatis: 生产环境不能使用 NoopDataScopeProvider，请接入真实数据权限 Provider 或关闭数据权限",
                            noopBeans));
                }
            }
            String[] idGenBeans = beanFactory.getBeanNamesForType(SnowflakeIdGenerator.class, true, false);
            for (String beanName : idGenBeans) {
                SnowflakeIdGenerator generator = beanFactory.getBean(beanName, SnowflakeIdGenerator.class);
                if (generator.isAutoAssignedNode()) {
                    violations.add(ProductionSafety.withBeanNames(
                            "chaos-mybatis: 生产环境不能使用自动推断节点的 SnowflakeIdGenerator，"
                                    + "请显式配置 chaos.mybatis.id-generator.worker-id 和 datacenter-id",
                            new String[]{beanName}));
                }
            }
            violations.addAll(encryptionViolations(environment, properties.getEncryption()));
            ProductionSafety.report(environment, violations);
        };
    }

    /**
     * 字段加密的生产配置检查：迁移用的明文兜底仍开启、盲索引密钥与数据密钥相同。
     *
     * <p>明文兜底开启时，列里任何不是密文格式的值都会被原样当作明文返回，存量明文迁移完成后应关闭；
     * 盲索引密钥与数据加密密钥相同会让一把密钥同时承担两种用途，任一用途泄漏都波及另一用途。</p>
     */
    static List<String> encryptionViolations(Environment environment, ChaosMybatisProperties.Encryption encryption) {
        if (encryption == null || !encryption.isEnabled()) {
            return List.of();
        }
        List<String> violations = new ArrayList<>();
        if (encryption.isPlaintextFallback()
                && !ProductionSafety.isAllowed(environment, PLAINTEXT_FALLBACK_ALLOW_NAME)) {
            violations.add("chaos-mybatis: 生产环境开启了 chaos.mybatis.encryption.plaintext-fallback，"
                    + "非密文格式的列值会被原样当作明文读取；存量数据用 FieldReencryptionService 加密完成后关闭"
                    + "（放行名称：" + PLAINTEXT_FALLBACK_ALLOW_NAME + "）");
        }
        byte[] blindIndexKey = decodeQuietly(encryption.getBlindIndexKey());
        if (blindIndexKey != null
                && encryption.getKeys().values().stream()
                        .map(ChaosMybatisAutoConfiguration::decodeQuietly)
                        .anyMatch(key -> key != null && java.security.MessageDigest.isEqual(key, blindIndexKey))
                && !ProductionSafety.isAllowed(environment, SHARED_BLIND_INDEX_KEY_ALLOW_NAME)) {
            violations.add("chaos-mybatis: chaos.mybatis.encryption.blind-index-key 与某个数据加密密钥相同，"
                    + "请为盲索引单独生成密钥（盲索引密钥更换后需要用 FieldReencryptionService 重算整列）"
                    + "（放行名称：" + SHARED_BLIND_INDEX_KEY_ALLOW_NAME + "）");
        }
        return violations;
    }

    private static byte[] decodeQuietly(String base64) {
        if (base64 == null || base64.isBlank()) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 注册 MyBatis Plus 内置拦截器。
     *
     * <p>顺序遵循 MyBatis Plus 推荐：多租户 → 数据权限 → 分页 → 乐观锁。</p>
     */
    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE - 100)
    @ConditionalOnMissingBean
    public MybatisPlusInterceptor mybatisPlusInterceptor(
            TenantIdProvider tenantIdProvider,
            DataScopeProvider dataScopeProvider,
            ChaosMybatisProperties properties,
            ObjectProvider<TenantRouteResolver> tenantRouteResolver) {
        DbType effectiveDbType = resolveEffectiveDbType(properties);
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        if (properties.getTenant().isEnabled()) {
            // 与动态路由数据源使用同一个路由键解析器，判断"连接是否确实落在租户独立库"时口径一致。
            ChaosTenantLineHandler tenantLineHandler = new ChaosTenantLineHandler(tenantIdProvider, properties,
                    effectiveDbType, tenantRouteResolver.getIfAvailable(TenantRouteResolver::defaultResolver));
            interceptor.addInnerInterceptor(new TenantLineInnerInterceptor(tenantLineHandler));
            if (properties.getTenant().isColumnGuardEnabled()) {
                interceptor.addInnerInterceptor(new TenantColumnGuardInnerInterceptor(tenantLineHandler));
            }
        }
        if (properties.getDataScope().isEnabled()) {
            interceptor.addInnerInterceptor(
                    new DataPermissionInterceptor(
                            new ChaosDataPermissionHandler(dataScopeProvider, properties, effectiveDbType)));
        }
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(effectiveDbType);
        long maxLimit = properties.getPagination().getMaxLimit();
        if (maxLimit > 0) {
            pagination.setMaxLimit(maxLimit);
        }
        pagination.setOverflow(properties.getPagination().isOverflow());
        interceptor.addInnerInterceptor(pagination);
        // 乐观锁插件始终注册：只对带 @Version 字段的实体生效，没有关闭的必要。
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        return interceptor;
    }

    private DbType resolveEffectiveDbType(ChaosMybatisProperties properties) {
        Environment env = environmentProvider == null ? null : environmentProvider.getIfAvailable();
        if (env != null && env.getProperty("chaos.mybatis.db-type") == null) {
            String url = env.getProperty("spring.datasource.url", "").toLowerCase(java.util.Locale.ROOT);
            if (url.startsWith("jdbc:postgresql:") || url.startsWith("jdbc:tc:postgresql:")) {
                return DbType.POSTGRE_SQL;
            }
            if (url.startsWith("jdbc:mariadb:") || url.startsWith("jdbc:tc:mariadb:")) {
                return DbType.MARIADB;
            }
            if (url.startsWith("jdbc:h2:")) {
                return DbType.H2;
            }
        }
        return properties.getDbType();
    }

    /**
     * 多租户动态物理库（{@code DATABASE}）与独立 Schema（{@code SCHEMA}）路由数据源装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({AbstractRoutingDataSource.class, ChaosDynamicRoutingDataSource.class})
    @ConditionalOnProperty(prefix = "chaos.mybatis.tenant", name = "routing-enabled", havingValue = "true")
    static class TenantRoutingDataSourceConfiguration {

        @Bean
        @ConditionalOnMissingBean(TenantSchemaSwitcher.class)
        public TenantSchemaSwitcher tenantSchemaSwitcher(ChaosMybatisProperties properties) {
            ChaosMybatisProperties.Tenant tenant = properties.getTenant();
            String prefix = tenant.getSchemaPrefix();
            Function<String, String> mapper = prefix.isEmpty() ? Function.identity() : id -> prefix + id;
            return new DefaultTenantSchemaSwitcher(tenant.getDefaultSchema(), mapper);
        }

        @Bean
        static TenantRoutingDataSourcePostProcessor chaosTenantRoutingDataSourcePostProcessor(
                ObjectProvider<TenantRouteResolver> routeResolverProvider,
                ObjectProvider<TenantDataSourceProvider> tenantDataSourceProvider,
                ObjectProvider<TenantSchemaSwitcher> schemaSwitcherProvider) {
            return new TenantRoutingDataSourcePostProcessor(
                    routeResolverProvider,
                    tenantDataSourceProvider,
                    schemaSwitcherProvider);
        }

        /**
         * 定期淘汰空闲的动态租户数据源；{@code chaos.mybatis.tenant.datasource-idle-timeout} 大于 0 时生效。
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosTenantDataSourceIdleEvictionTask")
        @ConditionalOnProperty(prefix = "chaos.mybatis.tenant", name = "datasource-idle-timeout")
        public com.chaos.autoconfigure.support.PeriodicTaskLifecycle chaosTenantDataSourceIdleEvictionTask(
                TenantRoutingDataSourcePostProcessor postProcessor, ChaosMybatisProperties properties) {
            java.time.Duration idleTimeout = properties.getTenant().getDatasourceIdleTimeout();
            boolean enabled = !idleTimeout.isZero() && !idleTimeout.isNegative();
            java.time.Duration half = enabled ? idleTimeout.dividedBy(2) : java.time.Duration.ofHours(1);
            java.time.Duration interval =
                    half.compareTo(java.time.Duration.ofMinutes(1)) < 0 ? java.time.Duration.ofMinutes(1) : half;
            return new com.chaos.autoconfigure.support.PeriodicTaskLifecycle(new com.chaos.core.schedule.PeriodicTask(
                    "tenant-datasource-idle-eviction", interval, interval, () -> {
                        ChaosDynamicRoutingDataSource routing = postProcessor.routingDataSource();
                        if (!enabled || routing == null) {
                            return;
                        }
                        int evicted = routing.evictIdleTenantDataSources(idleTimeout);
                        if (evicted > 0) {
                            org.slf4j.LoggerFactory.getLogger(ChaosMybatisAutoConfiguration.class)
                                    .info("Evicted {} idle tenant DataSource(s), idle for at least {}",
                                            evicted, idleTimeout);
                        }
                    }, null, interval));
        }
    }

    static final class TenantRoutingDataSourcePostProcessor implements BeanPostProcessor, DisposableBean {

        private final ObjectProvider<TenantRouteResolver> routeResolverProvider;

        private final ObjectProvider<TenantDataSourceProvider> tenantDataSourceProvider;

        private final ObjectProvider<TenantSchemaSwitcher> schemaSwitcherProvider;

        private volatile ChaosDynamicRoutingDataSource routingDataSource;

        ChaosDynamicRoutingDataSource routingDataSource() {
            return routingDataSource;
        }

        TenantRoutingDataSourcePostProcessor(
                ObjectProvider<TenantRouteResolver> routeResolverProvider,
                ObjectProvider<TenantDataSourceProvider> tenantDataSourceProvider,
                ObjectProvider<TenantSchemaSwitcher> schemaSwitcherProvider) {
            this.routeResolverProvider = routeResolverProvider;
            this.tenantDataSourceProvider = tenantDataSourceProvider;
            this.schemaSwitcherProvider = schemaSwitcherProvider;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (!"dataSource".equals(beanName)
                    || !(bean instanceof DataSource primary)
                    || bean instanceof ChaosDynamicRoutingDataSource) {
                return bean;
            }
            routingDataSource = new ChaosDynamicRoutingDataSource(
                    "primary",
                    primary,
                    Map.of("primary", primary),
                    routeResolverProvider.getIfAvailable(TenantRouteResolver::defaultResolver),
                    tenantDataSourceProvider.getIfAvailable(),
                    schemaSwitcherProvider.getIfAvailable(DefaultTenantSchemaSwitcher::new));
            return routingDataSource;
        }

        @Override
        public void destroy() throws Exception {
            if (routingDataSource != null) {
                routingDataSource.close();
            }
        }
    }

    /**
     * 启动期校验多租户物理路由与静态读写分离互斥关系，以及读写分离副本列表完整性。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosMybatisConfigurationVerifier")
    public SmartInitializingSingleton chaosMybatisConfigurationVerifier(ChaosMybatisProperties properties) {
        return () -> validateReadWriteAndTenantRouting(properties.getTenant().isRoutingEnabled(), properties.getReadWrite());
    }

    static void validateReadWriteAndTenantRouting(
            boolean tenantRoutingEnabled,
            ChaosMybatisProperties.ReadWrite readWrite) {
        if (!readWrite.isEnabled()) {
            return;
        }
        if (tenantRoutingEnabled) {
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "MyBatis 物理多租户路由与全局静态读写分离不能同时开启",
                    List.of(
                            "同时开启了 chaos.mybatis.tenant.routing-enabled=true 与 chaos.mybatis.read-write.enabled=true",
                            "物理分库/分 Schema 多租户路由按租户动态切换底层库或 Schema，而全局静态 read-write.replicas 会将只读事务固定导向共享副本，导致只读事务绕过租户物理隔离"),
                    List.of(
                            "物理多租户模式下关闭静态读写分离：chaos.mybatis.read-write.enabled=false（可在 TenantDataSourceProvider 内部按租户维度维护主从）",
                            "共享单库行级多租户模式下关闭物理路由：chaos.mybatis.tenant.routing-enabled=false")));
        }
        if (readWrite.getReplicas() == null || readWrite.getReplicas().isEmpty()) {
            throw emptyReplicasDiagnostic();
        }
    }

    private static ChaosDiagnosticException emptyReplicasDiagnostic() {
        return new ChaosDiagnosticException(ChaosDiagnostic.of(
                "读写分离已开启，但未配置任何只读副本数据源",
                "chaos.mybatis.read-write.enabled=true，但 chaos.mybatis.read-write.replicas 为空",
                "至少配置一个只读副本（如 chaos.mybatis.read-write.replicas[0].url / username / password），或设置 chaos.mybatis.read-write.enabled=false"));
    }

    /**
     * 读写分离：把 Spring Boot 创建的主数据源（Bean 名 {@code dataSource}）包装为
     * {@link LazyConnectionDataSourceProxy}，只读事务的连接取自副本。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy")
    @ConditionalOnProperty(prefix = "chaos.mybatis.read-write", name = "enabled", havingValue = "true")
    static class ReadWriteConfiguration {

        @Bean
        static ReadWriteDataSourcePostProcessor chaosReadWriteDataSourcePostProcessor(Environment environment) {
            ChaosMybatisProperties.ReadWrite readWrite = Binder.get(environment)
                    .bind("chaos.mybatis.read-write", ChaosMybatisProperties.ReadWrite.class)
                    .orElseGet(ChaosMybatisProperties.ReadWrite::new);
            readWrite.setEnabled(true);
            boolean tenantRoutingEnabled = Boolean.parseBoolean(
                    environment.getProperty("chaos.mybatis.tenant.routing-enabled", "false"));
            validateReadWriteAndTenantRouting(tenantRoutingEnabled, readWrite);
            return new ReadWriteDataSourcePostProcessor(readWrite);
        }
    }

    /**
     * 包装主数据源并持有副本连接池。
     */
    static final class ReadWriteDataSourcePostProcessor implements BeanPostProcessor, DisposableBean {

        private final ChaosMybatisProperties.ReadWrite readWrite;

        private RoundRobinDataSource replicas;

        ReadWriteDataSourcePostProcessor(ChaosMybatisProperties.ReadWrite readWrite) {
            this.readWrite = readWrite;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (!"dataSource".equals(beanName) || !(bean instanceof DataSource primary)
                    || bean instanceof LazyConnectionDataSourceProxy) {
                return bean;
            }
            List<ChaosMybatisProperties.Replica> configuredReplicas = readWrite.getReplicas();
            if (configuredReplicas == null || configuredReplicas.isEmpty()) {
                throw emptyReplicasDiagnostic();
            }
            List<DataSource> replicaDataSources = new ArrayList<>(configuredReplicas.size());
            for (int index = 0; index < configuredReplicas.size(); index++) {
                replicaDataSources.add(createReplica(configuredReplicas.get(index), index));
            }
            replicas = new RoundRobinDataSource(replicaDataSources,
                    readWrite.isFallbackToPrimary() ? primary : null,
                    readWrite.getUnhealthyBackoff(),
                    Clock.systemUTC());
            LazyConnectionDataSourceProxy proxy = new LazyConnectionDataSourceProxy(primary);
            proxy.setReadOnlyDataSource(replicas);
            return proxy;
        }

        @Override
        public void destroy() throws Exception {
            if (replicas != null) {
                replicas.close();
            }
        }

        private DataSource createReplica(ChaosMybatisProperties.Replica replica, int index) {
            if (replica.getUrl() == null || replica.getUrl().isBlank()) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "读写分离已开启，但只读副本缺少 url",
                        "chaos.mybatis.read-write.enabled=true 时 replicas 中每一项都必须配置 url",
                        "配置 chaos.mybatis.read-write.replicas[" + index + "].url / username / password，或关闭读写分离"));
            }
            DataSource dataSource = DataSourceBuilder.create()
                    .url(replica.getUrl())
                    .username(replica.getUsername())
                    .password(replica.getPassword())
                    .build();
            Map<String, String> poolSettings = new HashMap<>(Map.of(
                    "maximum-pool-size", String.valueOf(replica.getMaximumPoolSize()),
                    "read-only", "true",
                    "pool-name", "chaos-replica-" + index));
            if (replica.getConnectionTimeout() != null) {
                poolSettings.put("connection-timeout", String.valueOf(replica.getConnectionTimeout().toMillis()));
            }
            new Binder(new MapConfigurationPropertySource(poolSettings))
                    .bind("", Bindable.ofInstance(dataSource));
            return dataSource;
        }
    }
}
