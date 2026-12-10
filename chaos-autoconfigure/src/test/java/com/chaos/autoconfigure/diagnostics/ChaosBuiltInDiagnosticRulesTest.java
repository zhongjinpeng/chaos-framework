package com.chaos.autoconfigure.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.DisabledCategory;
import com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Finding;
import com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Severity;
import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.core.number.InMemorySequenceStore;
import com.chaos.core.push.InMemoryPushTicketStore;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.process.support.InMemoryProcessStore;
import com.chaos.security.api.access.AuthorizationPolicySource;
import com.chaos.security.api.signature.ApiCredentialProvider;
import com.chaos.security.api.signature.InMemoryNonceStore;
import com.chaos.security.api.signature.StaticApiCredentialProvider;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.chaos.service.task.InMemoryFileTaskRepository;
import com.chaos.storage.PolicyEnforcingObjectStorageClient;
import com.chaos.storage.StoragePolicy;
import com.chaos.storage.local.LocalObjectStorageClient;
import com.chaos.web.filter.TraceFilter;
import com.chaos.web.reactive.filter.ReactiveTraceWebFilter;
import com.chaos.web.reactive.idempotent.InMemoryReactiveIdempotentRepository;
import com.chaos.web.reactive.ratelimit.InMemoryReactiveRateLimiter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.mock.env.MockEnvironment;

/**
 * 内置诊断规则、脱敏与功能目录测试。
 */
class ChaosBuiltInDiagnosticRulesTest {

    private final MockEnvironment environment = new MockEnvironment();

    private final DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();

    /**
     * Redis 已启用但未配置 key 前缀时告警。
     */
    @Test
    void redisKeyPrefixRule() {
        assertThat(ChaosBuiltInDiagnosticRules.redisKeyPrefix(context(false, "redis")))
                .singleElement().extracting(Finding::severity).isEqualTo(Severity.WARN);

        environment.setProperty("chaos.redis.key-prefix", "order-service");
        assertThat(ChaosBuiltInDiagnosticRules.redisKeyPrefix(context(false, "redis"))).isEmpty();
        assertThat(ChaosBuiltInDiagnosticRules.redisKeyPrefix(context(false))).isEmpty();
    }

    /**
     * 非生产环境使用全部 13 种开发兜底实现时提前提示，生产模式交给生产安全检查。
     */
    @Test
    void developmentOnlyImplementationsRule(@TempDir Path tempDir) {
        beanFactory.registerSingleton("rateLimiter", new InMemoryRateLimiter());
        beanFactory.registerSingleton("idempotentRepo", new InMemoryIdempotentRepository());
        beanFactory.registerSingleton("idempotentRecordStore", new InMemoryIdempotentRecordStore());
        beanFactory.registerSingleton("jwtRevocation", new NoopJwtRevocationService());
        beanFactory.registerSingleton("processStore", new InMemoryProcessStore());
        beanFactory.registerSingleton("sequenceStore", new InMemorySequenceStore());
        beanFactory.registerSingleton("pushRelay", new LocalPushRelay());
        beanFactory.registerSingleton("pushTicketStore", new InMemoryPushTicketStore());
        beanFactory.registerSingleton("fileTaskRepo", new InMemoryFileTaskRepository());
        beanFactory.registerSingleton("nonceStore", new InMemoryNonceStore());
        beanFactory.registerSingleton("reactiveRateLimiter", new InMemoryReactiveRateLimiter(1024));
        beanFactory.registerSingleton("reactiveIdempotentRepo", new InMemoryReactiveIdempotentRepository(1024));
        beanFactory.registerSingleton("objectStorage", new PolicyEnforcingObjectStorageClient(
                new LocalObjectStorageClient(tempDir), new StoragePolicy(0, Set.of())));

        assertThat(ChaosBuiltInDiagnosticRules.developmentOnlyImplementations(context(false)))
                .singleElement()
                .satisfies(finding -> {
                    assertThat(finding.severity()).isEqualTo(Severity.INFO);
                    assertThat(finding.problem()).contains(
                            "InMemoryRateLimiter",
                            "InMemoryIdempotentRepository",
                            "InMemoryIdempotentRecordStore",
                            "NoopJwtRevocationService",
                            "InMemoryProcessStore",
                            "InMemorySequenceStore",
                            "LocalPushRelay",
                            "InMemoryPushTicketStore",
                            "InMemoryFileTaskRepository",
                            "InMemoryNonceStore",
                            "InMemoryReactiveRateLimiter",
                            "InMemoryReactiveIdempotentRepository",
                            "LocalObjectStorageClient");
                    assertThat(finding.fix()).contains("chaos-redis-starter");
                });
        assertThat(ChaosBuiltInDiagnosticRules.developmentOnlyImplementations(context(true))).isEmpty();
    }

    /**
     * 网关 JWT 未配置 issuer 或 audiences 时告警；关闭验签或使用 opaque 时不提示。
     */
    @Test
    void gatewayJwtIssuerAndAudienceRule() {
        assertThat(ChaosBuiltInDiagnosticRules.gatewayJwtIssuerAndAudience(context(false, "gateway"))).hasSize(1);

        environment.setProperty("spring.security.oauth2.resourceserver.jwt.issuer-uri", "https://auth.example.com");
        environment.setProperty("spring.security.oauth2.resourceserver.jwt.audiences[0]", "gateway");
        assertThat(ChaosBuiltInDiagnosticRules.gatewayJwtIssuerAndAudience(context(false, "gateway"))).isEmpty();

        MockEnvironment opaque = new MockEnvironment().withProperty("chaos.security.token.type", "opaque");
        assertThat(ChaosBuiltInDiagnosticRules.gatewayJwtIssuerAndAudience(
                new ChaosDiagnosticContext(opaque, beanFactory, false, Set.of("gateway")))).isEmpty();
    }

    /**
     * 部署在代理之后却没有可信代理时提示；开启信任身份头却没有可信代理时告警（覆盖 gateway、web 与 web-reactive）。
     */
    @Test
    void trustedProxiesRule() {
        environment.setProperty("server.forward-headers-strategy", "native");
        assertThat(ChaosBuiltInDiagnosticRules.trustedProxies(context(false, "gateway", "web", "web-reactive")))
                .extracting(Finding::feature).containsExactly("gateway", "web", "web-reactive");

        MockEnvironment identity = new MockEnvironment()
                .withProperty("chaos.web.forwarding.trust-identity-headers", "true")
                .withProperty("chaos.web.forwarding.trust-identity-headers", "true");
        assertThat(ChaosBuiltInDiagnosticRules.trustedProxies(
                new ChaosDiagnosticContext(identity, beanFactory, false, Set.of("web", "web-reactive"))))
                .hasSize(2)
                .allSatisfy(finding -> assertThat(finding.severity()).isEqualTo(Severity.WARN));

        MockEnvironment configured = new MockEnvironment()
                .withProperty("server.forward-headers-strategy", "native")
                .withProperty("chaos.web.forwarding.trusted-proxies", "10.0.0.0/8")
                .withProperty("chaos.web.forwarding.trusted-proxies", "10.0.0.0/8");
        assertThat(ChaosBuiltInDiagnosticRules.trustedProxies(
                new ChaosDiagnosticContext(configured, beanFactory, false, Set.of("web", "web-reactive")))).isEmpty();
    }

    /**
     * 授权服务器在代理之后或生产模式下没有配置可信代理时告警；配置后不再告警，开发环境直连时不告警。
     */
    @Test
    void authorizationTrustedProxiesRule() {
        MockEnvironment empty = new MockEnvironment();
        assertThat(ChaosBuiltInDiagnosticRules.trustedProxies(
                new ChaosDiagnosticContext(empty, beanFactory, false, Set.of("authorization")))).isEmpty();
        assertThat(ChaosBuiltInDiagnosticRules.trustedProxies(
                new ChaosDiagnosticContext(empty, beanFactory, true, Set.of("authorization"))))
                .singleElement()
                .satisfies(finding -> {
                    assertThat(finding.feature()).isEqualTo("authorization");
                    assertThat(finding.severity()).isEqualTo(Severity.WARN);
                });
        MockEnvironment proxied = new MockEnvironment().withProperty("server.forward-headers-strategy", "framework");
        assertThat(ChaosBuiltInDiagnosticRules.trustedProxies(
                new ChaosDiagnosticContext(proxied, beanFactory, false, Set.of("authorization")))).hasSize(1);
        MockEnvironment configured = new MockEnvironment()
                .withProperty("chaos.web.forwarding.trusted-proxies[0]", "10.0.0.0/8");
        assertThat(ChaosBuiltInDiagnosticRules.trustedProxies(
                new ChaosDiagnosticContext(configured, beanFactory, true, Set.of("authorization")))).isEmpty();
    }

    /**
     * 生产模式下放宽生产安全检查时告警。
     */
    @Test
    void productionSafetyRelaxedRule() {
        environment.setProperty("chaos.production-safety.fail-fast", "false");
        environment.setProperty("chaos.production-safety.allow-unsafe-defaults", "true");

        assertThat(ChaosBuiltInDiagnosticRules.productionSafetyRelaxed(context(true))).hasSize(2);
        assertThat(ChaosBuiltInDiagnosticRules.productionSafetyRelaxed(context(false))).isEmpty();
    }

    /**
     * WebFlux 应用（gateway / web-reactive）混入 chaos-web，以及 Servlet 应用（web）混入 chaos-web-reactive 双向检测。
     */
    @Test
    void servletLibraryInReactiveApplicationRule() {
        assertThat(ChaosBuiltInDiagnosticRules.servletLibraryInReactiveApplication(context(false, "gateway")))
                .singleElement().extracting(Finding::fix).asString().contains("chaos-gateway-starter");
        assertThat(ChaosBuiltInDiagnosticRules.servletLibraryInReactiveApplication(context(false, "web-reactive")))
                .singleElement().extracting(Finding::feature).isEqualTo("web");
        assertThat(ChaosBuiltInDiagnosticRules.servletLibraryInReactiveApplication(context(false, "web")))
                .singleElement().extracting(Finding::feature).isEqualTo("web-reactive");

        DefaultListableBeanFactory isolatedFactory = new DefaultListableBeanFactory();
        isolatedFactory.setBeanClassLoader(new FilteredClassLoader(ReactiveTraceWebFilter.class, TraceFilter.class));
        assertThat(ChaosBuiltInDiagnosticRules.servletLibraryInReactiveApplication(
                new ChaosDiagnosticContext(environment, isolatedFactory, false, Set.of("web", "web-reactive"))))
                .isEmpty();
    }

    /**
     * 敏感键名整体掩码，URL 只保留 scheme、host、port。
     */
    @Test
    void maskerShouldHideCredentials() {
        assertThat(ChaosSettingMasker.mask("spring.security.oauth2.resourceserver.opaquetoken.client-secret", "s3cr3t")).isEqualTo("******");
        assertThat(ChaosSettingMasker.mask("spring.datasource.password", "p")).isEqualTo("******");
        assertThat(ChaosSettingMasker.mask("access-token", "abc")).isEqualTo("******");
        assertThat(ChaosSettingMasker.mask("token.type", "JWT")).isEqualTo("JWT");
        assertThat(ChaosSettingMasker.mask("key-prefix", "order")).isEqualTo("order");
        assertThat(ChaosSettingMasker.endpoint("https://user:pass@auth.example.com:9443/oauth2/jwks?token=x"))
                .isEqualTo("https://auth.example.com:9443");
        assertThat(ChaosSettingMasker.endpoint("not a url")).isEqualTo("******");
    }

    /**
     * 条件消息归类。
     */
    @Test
    void shouldCategorizeConditionMessages() {
        assertThat(ChaosFeatureReporter.categorize("@ConditionalOnClass did not find required class 'x'"))
                .isEqualTo(DisabledCategory.MISSING_DEPENDENCY);
        assertThat(ChaosFeatureReporter.categorize("did not find reactive web application classes"))
                .isEqualTo(DisabledCategory.WEB_APPLICATION_TYPE);
        assertThat(ChaosFeatureReporter.categorize("@ConditionalOnProperty (chaos.job.enabled=true) found different value"))
                .isEqualTo(DisabledCategory.DISABLED_BY_PROPERTY);
    }

    /**
     * 每个自动装配（诊断自身除外）都必须在功能目录中登记，否则启动报告会漏掉该功能。
     */
    @Test
    void catalogShouldCoverEveryAutoConfiguration() throws IOException {
        List<String> imports;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(
                "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")) {
            assertThat(in).isNotNull();
            imports = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .filter(line -> !line.equals(ChaosDiagnosticsAutoConfiguration.class.getName()))
                    .toList();
        }

        assertThat(ChaosFeatureCatalog.entries())
                .extracting(ChaosFeatureCatalog.Entry::autoConfigurationClass)
                .containsExactlyInAnyOrderElementsOf(imports);
    }

    /**
     * 中英文标签按显示宽度对齐。
     */
    @Test
    void padShouldAlignByDisplayWidth() {
        assertThat(ChaosStartupReportRenderer.pad("gateway")).hasSize(17);
        assertThat(ChaosStartupReportRenderer.pad("缺少依赖")).hasSize(13);
    }

    /**
     * 授权服务器 Redis JWK 存储未配置加密密钥时告警；配置后不再提示。
     */
    @Test
    void unencryptedRedisJwkStoreRule() {
        assertThat(ChaosBuiltInDiagnosticRules.unencryptedRedisJwkStore(context(false, "authorization"))).isEmpty();

        environment.setProperty("chaos.authorization.jwk.store-type", "redis");
        assertThat(ChaosBuiltInDiagnosticRules.unencryptedRedisJwkStore(context(false))).isEmpty();
        assertThat(ChaosBuiltInDiagnosticRules.unencryptedRedisJwkStore(context(false, "authorization")))
                .singleElement().extracting(Finding::severity).isEqualTo(Severity.WARN);

        environment.setProperty("chaos.authorization.jwk.redis-encryption-key", "secret");
        assertThat(ChaosBuiltInDiagnosticRules.unencryptedRedisJwkStore(context(false, "authorization"))).isEmpty();
    }

    /**
     * JDBC 审计开启但仍同步写入时告警；开启异步后不再提示。
     */
    @Test
    void synchronousJdbcAuditRule() {
        assertThat(ChaosBuiltInDiagnosticRules.synchronousJdbcAudit(context(false))).isEmpty();

        environment.setProperty("chaos.audit.jdbc.enabled", "true");
        assertThat(ChaosBuiltInDiagnosticRules.synchronousJdbcAudit(context(false)))
                .singleElement().extracting(Finding::severity).isEqualTo(Severity.WARN);

        environment.setProperty("chaos.audit.async.enabled", "true");
        assertThat(ChaosBuiltInDiagnosticRules.synchronousJdbcAudit(context(false))).isEmpty();
    }

    /**
     * 声明 Redis 策略来源或动态开放 API 凭据来源却没有对应 Bean 时告警。
     */
    @Test
    void missingAuthorizationPolicySourceRule() {
        assertThat(ChaosBuiltInDiagnosticRules.missingAuthorizationPolicySource(context(false))).isEmpty();

        environment.setProperty("chaos.security.access.policy-source", "redis");
        environment.setProperty("chaos.gateway.access.policy-source", "redis");
        environment.setProperty("chaos.security.api-signature.credential-source", "redis");
        beanFactory.registerSingleton("staticCreds", new StaticApiCredentialProvider(List.of()));

        assertThat(ChaosBuiltInDiagnosticRules.missingAuthorizationPolicySource(context(false)))
                .hasSize(3)
                .extracting(Finding::feature)
                .containsExactly("security", "gateway", "security");

        beanFactory.registerSingleton("authorizationPolicySource", (AuthorizationPolicySource) List::of);
        beanFactory.registerSingleton("dynamicCreds", (ApiCredentialProvider) appId -> Optional.empty());
        assertThat(ChaosBuiltInDiagnosticRules.missingAuthorizationPolicySource(context(false))).isEmpty();
    }

    /**
     * 启用 Nacos 但未配置 namespace 时提示；生产模式仍使用 DEFAULT_GROUP 时告警。
     */
    @Test
    void nacosIsolationRule() {
        assertThat(ChaosBuiltInDiagnosticRules.nacosIsolation(context(true))).isEmpty();

        assertThat(ChaosBuiltInDiagnosticRules.nacosIsolation(context(false, "cloud-nacos")))
                .singleElement().extracting(Finding::severity).isEqualTo(Severity.INFO);

        assertThat(ChaosBuiltInDiagnosticRules.nacosIsolation(context(true, "cloud-nacos")))
                .hasSize(2)
                .extracting(Finding::severity)
                .containsOnly(Severity.WARN);

        environment.setProperty("spring.cloud.nacos.discovery.namespace", "prod-order");
        environment.setProperty("chaos.nacos.group", "ORDER_GROUP");
        assertThat(ChaosBuiltInDiagnosticRules.nacosIsolation(context(true, "cloud-nacos"))).isEmpty();
    }

    private ChaosDiagnosticContext context(boolean productionMode, String... enabledFeatures) {
        return new ChaosDiagnosticContext(environment, beanFactory, productionMode, Set.of(enabledFeatures));
    }
}
