package com.chaos.authorization.core;

import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.authorization.kickout.NoopAuthorizationKickoutService;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import com.chaos.core.constant.ProductionProfiles;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

/**
 * 授权服务器生产安全检查器。
 *
 * <p>该检查器在显式生产模式或命中生产 profile 时生效，用于阻止授权服务器携带本地开发默认值上线。
 * 与其他模块共用 {@code chaos.production-safety.*}：非标准生产 profile 用 {@code chaos.production-safety.profiles} 声明，
 * 也可以用 {@code chaos.production-safety.production-mode=true} 强制启用；迁移期逐项放行写入
 * {@code chaos.production-safety.allowed-unsafe-defaults}（{@code generated-jwk}、{@code localhost-issuer}、
 * {@code memory-authorization-store}、{@code memory-client-store}、{@code memory-session-registry}、
 * {@code noop-audit-publisher}、{@code noop-client-secret}、{@code noop-jwt-revocation-service}、
 * {@code noop-kickout-service}），{@code chaos.production-safety.allow-unsafe-defaults=true} 全部放行。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AuthorizationProductionSafetyChecker implements ApplicationRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(AuthorizationProductionSafetyChecker.class);

    private static final String PREFIX = "chaos.production-safety";

    private final ChaosAuthorizationProperties properties;

    private final Environment environment;

    private final RegisteredClientRepository registeredClientRepository;

    private final OAuth2AuthorizationService authorizationService;

    private final OAuth2AuthorizationConsentService authorizationConsentService;

    private final AuthorizationSessionRegistry sessionRegistry;

    private final AuthorizationKickoutService kickoutService;

    private final JwtRevocationService jwtRevocationService;

    private final AuditEventPublisher auditEventPublisher;

    private final boolean beanTypeChecksEnabled;

    private final AuthorizationRateLimiter authorizationRateLimiter;

    /**
     * 创建生产安全检查器。
     *
     * @param properties 授权服务器配置
     * @param environment Spring 环境
     */
    public AuthorizationProductionSafetyChecker(ChaosAuthorizationProperties properties, Environment environment) {
        this(
                properties,
                environment,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false
        );
    }

    /**
     * 创建包含实际 Bean 类型检查的生产安全检查器。
     *
     * @param properties 授权服务器配置
     * @param environment Spring 环境
     * @param registeredClientRepository OAuth2 客户端仓储
     * @param authorizationService OAuth2 授权仓储
     * @param authorizationConsentService OAuth2 授权同意仓储
     * @param sessionRegistry 授权会话索引
     * @param kickoutService 互踢服务
     * @param jwtRevocationService JWT 撤销服务
     * @param auditEventPublisher 审计发布器
     */
    public AuthorizationProductionSafetyChecker(
            ChaosAuthorizationProperties properties,
            Environment environment,
            RegisteredClientRepository registeredClientRepository,
            OAuth2AuthorizationService authorizationService,
            OAuth2AuthorizationConsentService authorizationConsentService,
            AuthorizationSessionRegistry sessionRegistry,
            AuthorizationKickoutService kickoutService,
            JwtRevocationService jwtRevocationService,
            AuditEventPublisher auditEventPublisher) {
        this(
                properties,
                environment,
                registeredClientRepository,
                authorizationService,
                authorizationConsentService,
                sessionRegistry,
                kickoutService,
                jwtRevocationService,
                auditEventPublisher,
                null
        );
    }

    /**
     * 创建包含实际 Bean 类型检查（含认证端点配额限流后端）的生产安全检查器。
     *
     * @param properties 授权服务器配置
     * @param environment Spring 环境
     * @param registeredClientRepository OAuth2 客户端仓储
     * @param authorizationService OAuth2 授权仓储
     * @param authorizationConsentService OAuth2 授权同意仓储
     * @param sessionRegistry 授权会话索引
     * @param kickoutService 互踢服务
     * @param jwtRevocationService JWT 撤销服务
     * @param auditEventPublisher 审计发布器
     * @param authorizationRateLimiter 认证端点配额守卫，可为 {@code null}
     */
    public AuthorizationProductionSafetyChecker(
            ChaosAuthorizationProperties properties,
            Environment environment,
            RegisteredClientRepository registeredClientRepository,
            OAuth2AuthorizationService authorizationService,
            OAuth2AuthorizationConsentService authorizationConsentService,
            AuthorizationSessionRegistry sessionRegistry,
            AuthorizationKickoutService kickoutService,
            JwtRevocationService jwtRevocationService,
            AuditEventPublisher auditEventPublisher,
            AuthorizationRateLimiter authorizationRateLimiter) {
        this.properties = properties;
        this.environment = environment;
        this.registeredClientRepository = registeredClientRepository;
        this.authorizationService = authorizationService;
        this.authorizationConsentService = authorizationConsentService;
        this.sessionRegistry = sessionRegistry;
        this.kickoutService = kickoutService;
        this.jwtRevocationService = jwtRevocationService;
        this.auditEventPublisher = auditEventPublisher;
        this.authorizationRateLimiter = authorizationRateLimiter;
        this.beanTypeChecksEnabled = true;
    }

    private AuthorizationProductionSafetyChecker(
            ChaosAuthorizationProperties properties,
            Environment environment,
            RegisteredClientRepository registeredClientRepository,
            OAuth2AuthorizationService authorizationService,
            OAuth2AuthorizationConsentService authorizationConsentService,
            AuthorizationSessionRegistry sessionRegistry,
            AuthorizationKickoutService kickoutService,
            JwtRevocationService jwtRevocationService,
            AuditEventPublisher auditEventPublisher,
            boolean beanTypeChecksEnabled) {
        this.properties = properties;
        this.environment = environment;
        this.registeredClientRepository = registeredClientRepository;
        this.authorizationService = authorizationService;
        this.authorizationConsentService = authorizationConsentService;
        this.sessionRegistry = sessionRegistry;
        this.kickoutService = kickoutService;
        this.jwtRevocationService = jwtRevocationService;
        this.auditEventPublisher = auditEventPublisher;
        this.authorizationRateLimiter = null;
        this.beanTypeChecksEnabled = beanTypeChecksEnabled;
    }

    /**
     * 应用启动后执行生产安全检查。
     *
     * <p>违规项（会导致凭据泄露、注销失效或重启全员掉线的配置）默认阻止启动；
     * 提示项（例如内存客户端仓储）只输出告警。</p>
     *
     * @param args 启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        Safety safety = Safety.from(environment);
        if (!safety.enabled() || safety.allowAll() || !isProductionMode(safety)) {
            return;
        }
        warnings(safety).forEach(warning -> LOGGER.warn("授权服务器生产安全提示: {}", warning));
        List<String> violations = violations(safety);
        if (violations.isEmpty()) {
            return;
        }
        ChaosDiagnostic diagnostic = new ChaosDiagnostic(
                "授权服务器生产安全检查未通过，检测到 " + violations.size() + " 项只适用于本地开发的配置",
                violations,
                List.of(
                        "按上面每一项替换为生产实现：客户端与授权记录使用 redis/jdbc 存储（引入 chaos-redis-starter"
                                + " 或配置 JdbcTemplate），配置持久化 JWK（chaos.authorization.jwk.*）、非默认客户端密钥和正式 issuer",
                        "迁移期确需临时放行：把上面每一项括号中的名称加入 chaos.production-safety.allowed-unsafe-defaults，"
                                + "或设置 chaos.production-safety.fail-fast=false（只告警）"));
        if (safety.failFast()) {
            throw new ChaosDiagnosticException(diagnostic);
        }
        LOGGER.warn(diagnostic.format());
    }

    private boolean isProductionMode(Safety safety) {
        Boolean productionMode = safety.productionMode();
        return productionMode == null ? isProductionProfile(safety) : productionMode;
    }

    private boolean isProductionProfile(Safety safety) {
        // 与全局 ProductionSafety 使用同一套判定：无法识别的 profile（online、release、live）按生产对待。
        return ProductionProfiles.isProduction(
                environment.getActiveProfiles(),
                safety.profiles(),
                safety.nonProductionProfiles(),
                safety.requireExplicitEnvironment());
    }

    private List<String> violations(Safety safety) {
        List<String> violations = new ArrayList<>();
        if (!safety.allowed("localhost-issuer") && isLocalhostIssuer(properties.getIssuer())) {
            violations.add("chaos.authorization.issuer 不能使用 localhost/127.0.0.1（放行名称：localhost-issuer）");
        }
        if (!safety.allowed("noop-client-secret") && hasNoopClientSecret()) {
            violations.add("chaos.authorization.client.secret/registrations.*.secret 不能使用 {noop} 明文密钥（放行名称：noop-client-secret）");
        }
        if (beanTypeChecksEnabled) {
            beanViolations(safety, violations);
        }
        if (properties.getToken().getType() == ChaosAuthorizationProperties.TokenType.JWT
                && !safety.allowed("generated-jwk")
                && usesGeneratedJwk(properties.getJwk())) {
            violations.add("chaos.authorization.jwk.public-key-location/private-key-location 必须配置固定密钥（放行名称：generated-jwk）");
        }
        if (properties.usesRedisJwkStore()
                && !safety.allowed("plaintext-redis-jwk")
                && isBlank(properties.getJwk().getRedisEncryptionKey())) {
            // 签名私钥明文放在 Redis：能读 Redis 的人（备份、只读账号、运维脚本）可以伪造任意租户任意用户的 token。
            violations.add("chaos.authorization.jwk.store-type=redis 时必须配置 chaos.authorization.jwk.redis-encryption-key"
                    + "（openssl rand -base64 32，所有实例相同），否则 JWT 签名私钥以明文保存在 Redis；"
                    + "Redis 中已有明文 JWKSet 时，全部实例配好密钥后再开启 chaos.authorization.jwk.redis-encryption-migrate=true"
                    + " 迁移为密文（放行名称：plaintext-redis-jwk）");
        }
        return violations;
    }

    /**
     * 收集不应阻断启动、但需要在生产日志中显式提示的配置风险。
     */
    private List<String> warnings(Safety safety) {
        List<String> warnings = new ArrayList<>();
        if (!safety.allowed("memory-client-store")
                && properties.getClient().getStoreType() == ChaosAuthorizationProperties.ClientStoreType.MEMORY) {
            warnings.add("chaos.authorization.client.store-type 使用 memory，重启后动态注册的客户端会丢失，多实例之间也不共享；持久化客户端请改用 redis 或 jdbc");
        }
        if (beanTypeChecksEnabled
                && !safety.allowed("memory-client-store")
                && registeredClientRepository instanceof InMemoryRegisteredClientRepository) {
            warnings.add("RegisteredClientRepository 使用 InMemoryRegisteredClientRepository，实例间不会共享客户端注册信息");
        }
        if (beanTypeChecksEnabled
                && !safety.allowed("memory-authorization-store")
                && authorizationConsentService instanceof InMemoryOAuth2AuthorizationConsentService) {
            warnings.add("OAuth2AuthorizationConsentService 使用 InMemoryOAuth2AuthorizationConsentService，"
                    + "重启或多实例部署时授权同意记录不会保留或共享");
        }
        if (beanTypeChecksEnabled
                && authorizationRateLimiter != null
                && authorizationRateLimiter.rateLimiter() instanceof InMemoryRateLimiter) {
            warnings.add("认证端点配额（chaos.authorization.rate-limit）使用 InMemoryRateLimiter，多实例部署时各实例独立计数，"
                    + "实际配额按实例数放大；提供 StringRedisTemplate（chaos-redis-starter）或 RateLimiter Bean 以共享计数");
        }
        return warnings;
    }

    private void beanViolations(Safety safety, List<String> violations) {
        if (!safety.allowed("memory-authorization-store")
                && authorizationService instanceof InMemoryOAuth2AuthorizationService) {
            violations.add("OAuth2AuthorizationService 生产环境不能使用 InMemoryOAuth2AuthorizationService（放行名称：memory-authorization-store）");
        }
        if (properties.getKickout().isEnabled()
                && !safety.allowed("memory-session-registry")
                && sessionRegistry instanceof InMemoryAuthorizationSessionRegistry) {
            violations.add("chaos.authorization.kickout 启用时生产环境不能使用 InMemoryAuthorizationSessionRegistry（放行名称：memory-session-registry）");
        }
        if (properties.getKickout().isEnabled()
                && !safety.allowed("noop-kickout-service")
                && kickoutService instanceof NoopAuthorizationKickoutService) {
            violations.add("chaos.authorization.kickout 启用时生产环境不能使用 NoopAuthorizationKickoutService（放行名称：noop-kickout-service）");
        }
        if (!safety.allowed("noop-jwt-revocation-service")
                && jwtRevocationService instanceof NoopJwtRevocationService) {
            violations.add("JwtRevocationService 生产环境不能使用 NoopJwtRevocationService（放行名称：noop-jwt-revocation-service）");
        }
        if (!safety.allowed("noop-audit-publisher")
                && (auditEventPublisher == null || auditEventPublisher instanceof NoopAuditEventPublisher)) {
            violations.add("授权服务器生产环境必须提供有效 AuditEventPublisher（放行名称：noop-audit-publisher）");
        }
    }

    private boolean isLocalhostIssuer(String issuer) {
        if (issuer == null || issuer.isBlank()) {
            return true;
        }
        String normalized = issuer.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("://localhost")
                || normalized.contains("://127.0.0.1")
                || normalized.contains("://0.0.0.0")
                || normalized.contains("://[::1]");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private boolean isNoopSecret(String secret) {
        return secret == null || secret.isBlank() || secret.trim().startsWith("{noop}");
    }

    private boolean hasNoopClientSecret() {
        if (properties.getClient().getRegistrations().isEmpty()) {
            return isNoopSecret(properties.getClient().getSecret());
        }
        return properties.getClient().getRegistrations().values().stream()
                .map(ChaosAuthorizationProperties.ClientRegistration::getSecret)
                .anyMatch(this::isNoopSecret);
    }

    private boolean usesGeneratedJwk(ChaosAuthorizationProperties.Jwk jwk) {
        if (properties.usesRedisJwkStore()) {
            return false;
        }
        return jwk.getPublicKeyLocation() == null
                || jwk.getPublicKeyLocation().isBlank()
                || jwk.getPrivateKeyLocation() == null
                || jwk.getPrivateKeyLocation().isBlank();
    }

    /**
     * 从 {@code chaos.production-safety.*} 读取的检查开关。
     */
    private record Safety(
            boolean enabled,
            Boolean productionMode,
            List<String> profiles,
            List<String> nonProductionProfiles,
            boolean requireExplicitEnvironment,
            boolean failFast,
            boolean allowAll,
            Set<String> allowedNames) {

        static Safety from(Environment environment) {
            Binder binder = Binder.get(environment);
            Set<String> allowed = new LinkedHashSet<>();
            binder.bind(PREFIX + ".allowed-unsafe-defaults", Bindable.listOf(String.class))
                    .orElseGet(List::of)
                    .stream()
                    .filter(name -> name != null && !name.isBlank())
                    .map(name -> name.trim().toLowerCase(Locale.ROOT))
                    .forEach(allowed::add);
            return new Safety(
                    binder.bind(PREFIX + ".enabled", Boolean.class).orElse(Boolean.TRUE),
                    binder.bind(PREFIX + ".production-mode", Boolean.class).orElse(null),
                    binder.bind(PREFIX + ".profiles", Bindable.listOf(String.class))
                            .orElse(ProductionProfiles.DEFAULTS),
                    binder.bind(PREFIX + ".non-production-profiles", Bindable.listOf(String.class))
                            .orElse(ProductionProfiles.NON_PRODUCTION_DEFAULTS),
                    binder.bind(PREFIX + ".require-explicit-environment", Boolean.class).orElse(Boolean.FALSE),
                    binder.bind(PREFIX + ".fail-fast", Boolean.class).orElse(Boolean.TRUE),
                    binder.bind(PREFIX + ".allow-unsafe-defaults", Boolean.class).orElse(Boolean.FALSE),
                    allowed);
        }

        boolean allowed(String name) {
            return allowAll || allowedNames.contains(name);
        }
    }
}
