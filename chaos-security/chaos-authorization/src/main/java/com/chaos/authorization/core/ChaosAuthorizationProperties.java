package com.chaos.authorization.core;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 授权服务器配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.authorization")
public class ChaosAuthorizationProperties {

    /**
     * 是否启用授权服务器自动装配。
     */
    private boolean enabled = true;

    /**
     * OAuth2 issuer 地址。
     */
    @NotBlank(message = "chaos.authorization.issuer must not be blank")
    private String issuer = "http://localhost:9000";

    /**
     * access token 有效期。
     */
    @NotNull(message = "chaos.authorization.access-token-ttl must not be null")
    private Duration accessTokenTtl = Duration.ofHours(2);

    /**
     * refresh token 有效期。
     */
    @NotNull(message = "chaos.authorization.refresh-token-ttl must not be null")
    private Duration refreshTokenTtl = Duration.ofDays(30);

    /**
     * 是否复用 refresh token。
     */
    private boolean reuseRefreshTokens = false;

    /**
     * 授权服务器默认安全链（非 OAuth2 协议端点）额外放行的匿名访问路径列表。
     *
     * <p>默认已包含 {@code /login}、{@code /error}、{@code /actuator/health/**} 以及按开关启用的验证码、退出登录、短信发码路径；
     * 业务若需在内网暴露 {@code /actuator/prometheus}、{@code /actuator/info} 或自定义公开接口，可通过本配置项显式追加。</p>
     */
    @NotNull(message = "chaos.authorization.permit-all-paths must not be null")
    private List<String> permitAllPaths = new ArrayList<>();

    /**
     * 可信反向代理 IP 或 CIDR 列表，只有直连对端命中时才从 {@code X-Forwarded-For} / {@code X-Real-IP} 解析登录 IP。
     *
     * <p>默认空列表：不信任任何代理，登录审计、会话记录中的 IP 取直连地址。授权服务器部署在网关、Ingress 或负载均衡
     * 之后时，配置这些代理所在网段，例如 {@code 10.0.0.0/8}。未配置时回退读取 {@code chaos.web.forwarding.trusted-proxies}。</p>
     */
    @NotNull(message = "chaos.authorization.trusted-proxies must not be null")
    private List<String> trustedProxies = new ArrayList<>();

    /**
     * token 存储与格式配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.token must not be null")
    private Token token = new Token();

    /**
     * refresh token 安全配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.refresh-token must not be null")
    private RefreshToken refreshToken = new RefreshToken();

    /**
     * 登录互踢配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.kickout must not be null")
    private Kickout kickout = new Kickout();

    /**
     * grant_type 配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.grant must not be null")
    private Grant grant = new Grant();

    /**
     * JWK 密钥配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.jwk must not be null")
    private Jwk jwk = new Jwk();

    /**
     * 客户端配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.client must not be null")
    private Client client = new Client();

    /**
     * OAuth2 授权同意记录存储配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.consent must not be null")
    private Consent consent = new Consent();

    /**
     * 生产安全检查配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.production-safety must not be null")
    private ProductionSafety productionSafety = new ProductionSafety();

    /**
     * 退出登录端点配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.logout must not be null")
    private Logout logout = new Logout();

    /**
     * 图形验证码配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.captcha must not be null")
    private Captcha captcha = new Captcha();

    /**
     * 登录失败锁定配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.login-lock must not be null")
    private LoginLock loginLock = new LoginLock();

    /**
     * JWT 签名密钥共享存储配置（兼容 {@code chaos.authorization.jwt.store-type=redis}）。
     */
    @Valid
    @NotNull(message = "chaos.authorization.jwt must not be null")
    private Jwt jwt = new Jwt();

    /**
     * 短信验证码存储与可选发码端点配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.sms must not be null")
    private Sms sms = new Sms();

    /**
     * 授权会话管理 Actuator 端点配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.session-endpoint must not be null")
    private SessionEndpoint sessionEndpoint = new SessionEndpoint();

    /**
     * 认证端点配额（短信发码、password / sms_code 登录、图形验证码创建），按客户端 IP、手机号与全局维度限流。
     */
    @Valid
    @NotNull(message = "chaos.authorization.rate-limit must not be null")
    private RateLimit rateLimit = new RateLimit();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? new ArrayList<>() : trustedProxies;
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public Duration getAccessTokenTtl() {
        return accessTokenTtl;
    }

    public void setAccessTokenTtl(Duration accessTokenTtl) {
        this.accessTokenTtl = accessTokenTtl;
    }

    public Duration getRefreshTokenTtl() {
        return refreshTokenTtl;
    }

    public void setRefreshTokenTtl(Duration refreshTokenTtl) {
        this.refreshTokenTtl = refreshTokenTtl;
    }

    public boolean isReuseRefreshTokens() {
        return reuseRefreshTokens;
    }

    public void setReuseRefreshTokens(boolean reuseRefreshTokens) {
        this.reuseRefreshTokens = reuseRefreshTokens;
    }

    public List<String> getPermitAllPaths() {
        return List.copyOf(permitAllPaths);
    }

    public void setPermitAllPaths(List<String> permitAllPaths) {
        this.permitAllPaths = permitAllPaths == null ? new ArrayList<>() : new ArrayList<>(permitAllPaths);
    }

    public Token getToken() {
        return token;
    }

    public void setToken(Token token) {
        this.token = token == null ? new Token() : token;
    }

    public RefreshToken getRefreshToken() {
        return refreshToken;
    }

    public void setRefreshToken(RefreshToken refreshToken) {
        this.refreshToken = refreshToken == null ? new RefreshToken() : refreshToken;
    }

    public Kickout getKickout() {
        return kickout;
    }

    public void setKickout(Kickout kickout) {
        this.kickout = kickout == null ? new Kickout() : kickout;
    }

    public Grant getGrant() {
        return grant;
    }

    public void setGrant(Grant grant) {
        this.grant = grant == null ? new Grant() : grant;
    }

    public Jwk getJwk() {
        return jwk;
    }

    public void setJwk(Jwk jwk) {
        this.jwk = jwk == null ? new Jwk() : jwk;
    }

    public Client getClient() {
        return client;
    }

    public void setClient(Client client) {
        this.client = client == null ? new Client() : client;
    }

    public Consent getConsent() {
        return consent;
    }

    public void setConsent(Consent consent) {
        this.consent = consent == null ? new Consent() : consent;
    }

    public ProductionSafety getProductionSafety() {
        return productionSafety;
    }

    public void setProductionSafety(ProductionSafety productionSafety) {
        this.productionSafety = productionSafety == null ? new ProductionSafety() : productionSafety;
    }

    public Logout getLogout() {
        return logout;
    }

    public void setLogout(Logout logout) {
        this.logout = logout == null ? new Logout() : logout;
    }

    public Captcha getCaptcha() {
        return captcha;
    }

    public void setCaptcha(Captcha captcha) {
        this.captcha = captcha == null ? new Captcha() : captcha;
    }

    public LoginLock getLoginLock() {
        return loginLock;
    }

    public void setLoginLock(LoginLock loginLock) {
        this.loginLock = loginLock == null ? new LoginLock() : loginLock;
    }

    public Jwt getJwt() {
        return jwt;
    }

    public void setJwt(Jwt jwt) {
        this.jwt = jwt == null ? new Jwt() : jwt;
    }

    public Sms getSms() {
        return sms;
    }

    public void setSms(Sms sms) {
        this.sms = sms == null ? new Sms() : sms;
    }

    public SessionEndpoint getSessionEndpoint() {
        return sessionEndpoint;
    }

    public void setSessionEndpoint(SessionEndpoint sessionEndpoint) {
        this.sessionEndpoint = sessionEndpoint == null ? new SessionEndpoint() : sessionEndpoint;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit == null ? new RateLimit() : rateLimit;
    }

    /**
     * 判断是否启用基于 Redis 的集群共享 JWK 存储（兼容 {@code chaos.authorization.jwt.store-type=redis}
     * 与 {@code chaos.authorization.jwk.store-type=redis}）。
     */
    public boolean usesRedisJwkStore() {
        return jwt.getStoreType() == JwkStoreType.REDIS || jwk.getStoreType() == JwkStoreType.REDIS;
    }

    /**
     * 用户名密码登录失败锁定配置。
     *
     * <p>password grant 默认开启且验证码默认关闭，没有失败锁定时 token 端点可以被无限次尝试密码。
     * 锁定维度为"租户 + 用户名"，客户端 IP 维度的配额见 {@code chaos.authorization.rate-limit}。</p>
     */
    public static class LoginLock {

        /**
         * 是否启用登录失败锁定。
         */
        private boolean enabled = true;

        /**
         * 锁定前允许的连续失败次数。
         */
        @Min(value = 1, message = "chaos.authorization.login-lock.max-failures must be positive")
        private int maxFailures = 5;

        /**
         * 锁定时长，同时也是失败计数的统计窗口。
         */
        @NotNull(message = "chaos.authorization.login-lock.lock-duration must not be null")
        private Duration lockDuration = Duration.ofMinutes(15);

        /**
         * Redis 存储 key 前缀；存在 StringRedisTemplate 时使用 Redis 实现，否则退化为单实例内存实现。
         */
        @NotBlank(message = "chaos.authorization.login-lock.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:login-failure";

        /**
         * 内存实现最多保留的计数条目数。
         */
        @Min(value = 1, message = "chaos.authorization.login-lock.max-local-entries must be positive")
        private int maxLocalEntries = 100_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxFailures() {
            return maxFailures;
        }

        public void setMaxFailures(int maxFailures) {
            this.maxFailures = maxFailures;
        }

        public Duration getLockDuration() {
            return lockDuration;
        }

        public void setLockDuration(Duration lockDuration) {
            this.lockDuration = lockDuration;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = redisKeyPrefix;
        }

        public int getMaxLocalEntries() {
            return maxLocalEntries;
        }

        public void setMaxLocalEntries(int maxLocalEntries) {
            this.maxLocalEntries = maxLocalEntries;
        }
    }

    /**
     * 图形验证码配置。
     */
    public static class Captcha {

        /**
         * 是否启用图形验证码端点；启用后需要 Redis 存储验证码（多实例间共享、消费后立即失效）。
         */
        private boolean enabled = false;

        /**
         * 获取图形验证码的端点路径。
         */
        @NotBlank(message = "chaos.authorization.captcha.path must not be blank")
        private String path = "/api/v1/auth/captcha";

        /**
         * 验证码有效期。
         */
        @NotNull(message = "chaos.authorization.captcha.ttl must not be null")
        private Duration ttl = Duration.ofMinutes(2);

        /**
         * 验证码字符数，最少 4 位。
         */
        @Min(value = 4, message = "chaos.authorization.captcha.length must be at least 4")
        private int length = 4;

        /**
         * 验证码图片宽度（像素），最小 96。
         */
        @Min(value = 96, message = "chaos.authorization.captcha.width must be at least 96")
        private int width = 128;

        /**
         * 验证码图片高度（像素），最小 36。
         */
        @Min(value = 36, message = "chaos.authorization.captcha.height must be at least 36")
        private int height = 44;

        /**
         * 验证码在 Redis 中的 key 前缀。
         */
        @NotBlank(message = "chaos.authorization.captcha.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:captcha";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }

        public int getLength() {
            return length;
        }

        public void setLength(int length) {
            this.length = length;
        }

        public int getWidth() {
            return width;
        }

        public void setWidth(int width) {
            this.width = width;
        }

        public int getHeight() {
            return height;
        }

        public void setHeight(int height) {
            this.height = height;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = redisKeyPrefix;
        }
    }

    /**
     * 默认 grant_type 开关配置。
     */
    public static class Grant {

        /**
         * 是否启用默认用户名密码登录。
         */
        private boolean defaultPasswordEnabled = true;

        /**
         * 是否启用默认手机号验证码登录。
         */
        private boolean defaultSmsEnabled = true;

        public boolean isDefaultPasswordEnabled() {
            return defaultPasswordEnabled;
        }

        public void setDefaultPasswordEnabled(boolean defaultPasswordEnabled) {
            this.defaultPasswordEnabled = defaultPasswordEnabled;
        }

        public boolean isDefaultSmsEnabled() {
            return defaultSmsEnabled;
        }

        public void setDefaultSmsEnabled(boolean defaultSmsEnabled) {
            this.defaultSmsEnabled = defaultSmsEnabled;
        }
    }

    /**
     * 退出登录端点配置。
     */
    public static class Logout {

        /**
         * 是否启用框架统一的退出登录端点。
         */
        private boolean enabled = true;

        /**
         * 退出登录端点路径。
         */
        @NotBlank(message = "chaos.authorization.logout.path must not be blank")
        private String path = "/api/v1/auth/logout";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }
    }

    /**
     * token 格式与存储配置。
     */
    public static class Token {

        /**
         * token 类型，JWT 为自包含 token，REDIS 为引用 token。
         */
        @NotNull(message = "chaos.authorization.token.type must not be null")
        private TokenType type = TokenType.JWT;

        /**
         * Redis token 模式下使用的 key 前缀。
         */
        @NotBlank(message = "chaos.authorization.token.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization";

        public TokenType getType() {
            return type;
        }

        public void setType(TokenType type) {
            this.type = type == null ? TokenType.JWT : type;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = redisKeyPrefix;
        }
    }

    /**
     * refresh token 安全配置。
     */
    public static class RefreshToken {

        /**
         * 是否启用 refresh token 安全增强。
         */
        private boolean securityEnabled = true;

        /**
         * 检测到重放嫌疑时是否写入审计。
         */
        private boolean auditReplayEnabled = true;

        /**
         * 已轮换 refresh token 重放墓碑在 Redis 中的 key 前缀。
         */
        @NotBlank(message = "chaos.authorization.refresh-token.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:refresh-tombstone";

        /**
         * 本地内存重放墓碑最多保留的条目数。
         */
        @Min(value = 1, message = "chaos.authorization.refresh-token.max-local-tombstones must be positive")
        private int maxLocalTombstones = 10_000;

        public boolean isSecurityEnabled() {
            return securityEnabled;
        }

        public void setSecurityEnabled(boolean securityEnabled) {
            this.securityEnabled = securityEnabled;
        }

        public boolean isAuditReplayEnabled() {
            return auditReplayEnabled;
        }

        public void setAuditReplayEnabled(boolean auditReplayEnabled) {
            this.auditReplayEnabled = auditReplayEnabled;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = (redisKeyPrefix == null || redisKeyPrefix.isBlank())
                    ? "chaos:authorization:refresh-tombstone"
                    : redisKeyPrefix;
        }

        public int getMaxLocalTombstones() {
            return maxLocalTombstones;
        }

        public void setMaxLocalTombstones(int maxLocalTombstones) {
            this.maxLocalTombstones = maxLocalTombstones;
        }
    }

    /**
     * OAuth2 授权同意记录存储配置。
     */
    public static class Consent {

        /**
         * OAuth2 授权同意记录的存储方式；AUTO 按 token/client 存储方式自动选择。
         */
        @NotNull(message = "chaos.authorization.consent.store-type must not be null")
        private ConsentStoreType storeType = ConsentStoreType.AUTO;

        /**
         * 授权同意记录在 Redis 中的 key 前缀。
         */
        @NotBlank(message = "chaos.authorization.consent.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:consent";

        public ConsentStoreType getStoreType() {
            return storeType;
        }

        public void setStoreType(ConsentStoreType storeType) {
            this.storeType = storeType == null ? ConsentStoreType.AUTO : storeType;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = redisKeyPrefix;
        }
    }

    /**
     * 登录互踢配置。
     */
    public static class Kickout {

        /**
         * 是否启用互踢。
         */
        private boolean enabled = false;

        /**
         * 互踢范围。
         */
        @NotNull(message = "chaos.authorization.kickout.scope must not be null")
        private Scope scope = Scope.CLIENT;

        /**
         * 授权会话索引类型。
         */
        @NotNull(message = "chaos.authorization.kickout.session-registry-type must not be null")
        private SessionRegistryType sessionRegistryType = SessionRegistryType.AUTO;

        /**
         * Redis 授权会话索引 key 前缀。
         */
        @NotBlank(message = "chaos.authorization.kickout.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:kickout";

        /**
         * 本地内存授权会话索引最多保留的会话数。
         */
        @Min(value = 1, message = "chaos.authorization.kickout.max-local-sessions must be positive")
        private int maxLocalSessions = 10_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Scope getScope() {
            return scope;
        }

        public void setScope(Scope scope) {
            this.scope = scope == null ? Scope.CLIENT : scope;
        }

        public SessionRegistryType getSessionRegistryType() {
            return sessionRegistryType;
        }

        public void setSessionRegistryType(SessionRegistryType sessionRegistryType) {
            this.sessionRegistryType = sessionRegistryType == null ? SessionRegistryType.AUTO : sessionRegistryType;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = redisKeyPrefix;
        }

        public int getMaxLocalSessions() {
            return maxLocalSessions;
        }

        public void setMaxLocalSessions(int maxLocalSessions) {
            this.maxLocalSessions = maxLocalSessions;
        }
    }

    /**
     * JWK 密钥配置。
     */
    public static class Jwk {

        /**
         * RSA 公钥 PEM 文件路径。
         */
        private String publicKeyLocation;

        /**
         * RSA 私钥 PEM 文件路径。
         */
        private String privateKeyLocation;

        /**
         * JWK key id。
         */
        @NotBlank(message = "chaos.authorization.jwk.key-id must not be blank")
        private String keyId = UUID.randomUUID().toString();

        /**
         * 轮换前的旧公钥，只用于发布到 JWKS 端点和验签，不用于签发。
         *
         * <p>密钥轮换时把旧公钥放在这里保留到旧 token 全部过期（至少一个 access token TTL），
         * 避免切换签名密钥的瞬间所有在途 token 验签失败。</p>
         */
        @Valid
        @NotNull(message = "chaos.authorization.jwk.previous-public-keys must not be null")
        private List<PreviousKey> previousPublicKeys = new ArrayList<>();

        /**
         * JWK 存储方式：LOCAL 使用本地 PEM 或启动生成密钥；REDIS 通过 Redis 共享与动态轮换 JWK 集合。
         */
        @NotNull(message = "chaos.authorization.jwk.store-type must not be null")
        private JwkStoreType storeType = JwkStoreType.LOCAL;

        /**
         * Redis JWK 存储 key（当 store-type=redis 时生效）。
         */
        @NotBlank(message = "chaos.authorization.jwk.redis-key must not be blank")
        private String redisKey = "chaos:authorization:jwk:set";

        /**
         * Redis JWK 本地短期缓存刷新周期。
         */
        @NotNull(message = "chaos.authorization.jwk.cache-ttl must not be null")
        private Duration cacheTtl = Duration.ofMinutes(1);

        /**
         * Redis JWK 存储的 AES-256-GCM 加密密钥（store-type=redis 时生效，{@code chaos.authorization.jwt.store-type=redis}
         * 同样使用该配置）。
         *
         * <p>取值为 Base64 编码的 32 字节随机密钥（推荐，{@code openssl rand -base64 32}），或至少 32 个字符的口令；
         * 建议通过环境变量注入，例如 {@code CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY}。所有授权服务器实例必须相同。
         * 配置后新建的 JWKSet 以密文写入 Redis；Redis 中已有的明文 JWKSet 默认保持明文读写（含密钥轮换），
         * 需要开启 {@code chaos.authorization.jwk.redis-encryption-migrate} 才迁移为密文。为空时保持明文存储
         * （兼容旧版本），启动诊断会给出告警。</p>
         */
        private String redisEncryptionKey;

        /**
         * 是否把 Redis 中已有的明文 JWKSet 迁移为密文（需同时配置 {@code redis-encryption-key}），默认关闭。
         *
         * <p>滚动升级分两步：先让所有实例升级并配置相同的 {@code redis-encryption-key}（此时明文保持明文，
         * 旧实例仍可读取）；全部实例完成后再开启本开关并重启，下一次加载或密钥轮换时以 CAS 原子迁移为密文。
         * 迁移后未配置密钥的实例将无法读取 JWKSet。</p>
         */
        private boolean redisEncryptionMigrate;

        public JwkStoreType getStoreType() {
            return storeType;
        }

        public void setStoreType(JwkStoreType storeType) {
            this.storeType = storeType == null ? JwkStoreType.LOCAL : storeType;
        }

        public String getRedisKey() {
            return redisKey;
        }

        public void setRedisKey(String redisKey) {
            this.redisKey = (redisKey == null || redisKey.isBlank()) ? "chaos:authorization:jwk:set" : redisKey;
        }

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl == null ? Duration.ofMinutes(1) : cacheTtl;
        }

        public String getRedisEncryptionKey() {
            return redisEncryptionKey;
        }

        public void setRedisEncryptionKey(String redisEncryptionKey) {
            this.redisEncryptionKey = redisEncryptionKey;
        }

        public boolean isRedisEncryptionMigrate() {
            return redisEncryptionMigrate;
        }

        public void setRedisEncryptionMigrate(boolean redisEncryptionMigrate) {
            this.redisEncryptionMigrate = redisEncryptionMigrate;
        }

        public List<PreviousKey> getPreviousPublicKeys() {
            return previousPublicKeys;
        }

        public void setPreviousPublicKeys(List<PreviousKey> previousPublicKeys) {
            this.previousPublicKeys = previousPublicKeys == null ? new ArrayList<>() : previousPublicKeys;
        }

        public String getPublicKeyLocation() {
            return publicKeyLocation;
        }

        public void setPublicKeyLocation(String publicKeyLocation) {
            this.publicKeyLocation = publicKeyLocation;
        }

        public String getPrivateKeyLocation() {
            return privateKeyLocation;
        }

        public void setPrivateKeyLocation(String privateKeyLocation) {
            this.privateKeyLocation = privateKeyLocation;
        }

        public String getKeyId() {
            return keyId;
        }

        public void setKeyId(String keyId) {
            this.keyId = keyId;
        }
    }

    /**
     * 轮换保留的旧公钥。
     */
    public static class PreviousKey {

        /**
         * 旧密钥的 key id，必须与旧 token header 中的 kid 一致。
         */
        @NotBlank(message = "chaos.authorization.jwk.previous-public-keys.key-id must not be blank")
        private String keyId;

        /**
         * 旧 RSA 公钥 PEM 文件路径，支持 classpath: 前缀。
         */
        @NotBlank(message = "chaos.authorization.jwk.previous-public-keys.public-key-location must not be blank")
        private String publicKeyLocation;

        public String getKeyId() {
            return keyId;
        }

        public void setKeyId(String keyId) {
            this.keyId = keyId;
        }

        public String getPublicKeyLocation() {
            return publicKeyLocation;
        }

        public void setPublicKeyLocation(String publicKeyLocation) {
            this.publicKeyLocation = publicKeyLocation;
        }
    }

    /**
     * OAuth2 客户端配置。
     */
    public static class Client {

        /**
         * 客户端仓储模式。
         */
        @NotNull(message = "chaos.authorization.client.store-type must not be null")
        private ClientStoreType storeType = ClientStoreType.MEMORY;

        /**
         * 默认内存客户端 ID。
         */
        @NotBlank(message = "chaos.authorization.client.id must not be blank")
        private String id = "chaos-client";

        /**
         * 默认内存客户端密钥。
         */
        @NotBlank(message = "chaos.authorization.client.secret must not be blank")
        private String secret = "{noop}chaos-secret";

        /**
         * 默认内存客户端 scopes。
         */
        private String[] scopes = {"read", "write"};

        /**
         * Redis 客户端仓储的键前缀，仅 store-type=redis 时使用。
         */
        @NotBlank(message = "chaos.authorization.client.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:client";

        /**
         * 多客户端注册配置；非空时替代单客户端 id/secret/scopes 配置。
         */
        @Valid
        @NotNull(message = "chaos.authorization.client.registrations must not be null")
        private Map<String, ClientRegistration> registrations = new LinkedHashMap<>();

        public ClientStoreType getStoreType() {
            return storeType;
        }

        public void setStoreType(ClientStoreType storeType) {
            this.storeType = storeType == null ? ClientStoreType.MEMORY : storeType;
        }

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String[] getScopes() {
            return scopes.clone();
        }

        public void setScopes(String[] scopes) {
            this.scopes = scopes == null ? new String[0] : scopes.clone();
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = redisKeyPrefix;
        }

        public Map<String, ClientRegistration> getRegistrations() {
            return Map.copyOf(registrations);
        }

        public void setRegistrations(Map<String, ClientRegistration> registrations) {
            this.registrations = registrations == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(registrations);
        }
    }

    /**
     * 单个 OAuth2 客户端注册。
     */
    public static class ClientRegistration {

        /**
         * 客户端 ID；未配置时使用 registrations 下的键名。
         */
        private String clientId;

        /**
         * 已编码的客户端密钥。
         */
        @NotBlank(message = "chaos.authorization.client.registrations.*.secret must not be blank")
        private String secret;

        /**
         * 客户端认证方式。
         */
        private String[] authenticationMethods = {"client_secret_basic", "client_secret_post"};

        /**
         * 允许使用的授权类型。
         */
        private String[] grantTypes = {"password", "refresh_token"};

        /**
         * 允许申请的 scopes。
         */
        private String[] scopes = {"read", "write"};

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String[] getAuthenticationMethods() {
            return authenticationMethods.clone();
        }

        public void setAuthenticationMethods(String[] authenticationMethods) {
            this.authenticationMethods = authenticationMethods == null
                    ? new String[0]
                    : authenticationMethods.clone();
        }

        public String[] getGrantTypes() {
            return grantTypes.clone();
        }

        public void setGrantTypes(String[] grantTypes) {
            this.grantTypes = grantTypes == null ? new String[0] : grantTypes.clone();
        }

        public String[] getScopes() {
            return scopes.clone();
        }

        public void setScopes(String[] scopes) {
            this.scopes = scopes == null ? new String[0] : scopes.clone();
        }
    }

    /**
     * 生产安全检查配置。
     */
    public static class ProductionSafety {

        /**
         * 是否按生产模式执行安全检查；为空时根据 profiles 自动判断。
         */
        private Boolean productionMode;

        /**
         * 是否启用生产安全检查。
         */
        private boolean enabled = true;

        /**
         * 发现违规项时是否阻止启动。
         *
         * <p>默认 {@code true}：默认 client secret、临时 JWK、localhost issuer、Noop 撤销服务等问题上线后
         * 分别意味着公开凭据、重启全员掉线、注销不生效，必须在启动阶段暴露而不是淹没在 WARN 日志里。
         * 迁移期可以用各项 {@code allow-*} 开关逐项放宽，或临时设置为 {@code false} 只告警。</p>
         */
        private boolean failFast = true;

        public boolean isFailFast() {
            return failFast;
        }

        public void setFailFast(boolean failFast) {
            this.failFast = failFast;
        }

        /**
         * 识别为生产环境的 Spring profile 名称，默认 {@code prod,production,prd}。
         *
         * <p>必须与全局 {@code chaos.production-safety.profiles} 的默认值（{@code ProductionProfiles.DEFAULTS}）保持一致：
         * 这里保留字面量是为了让 configuration processor 能生成默认值元数据，一致性由单元测试保证。</p>
         */
        private String[] profiles = {"prod", "production", "prd"};

        /**
         * 是否允许生产环境使用内存客户端仓储。
         */
        private boolean allowMemoryClientStore = false;

        /**
         * 是否允许生产环境使用内存授权和授权同意仓储。
         */
        private boolean allowMemoryAuthorizationStore = false;

        /**
         * 是否允许生产环境在启用互踢时使用本地内存会话索引。
         */
        private boolean allowMemorySessionRegistry = false;

        /**
         * 是否允许生产环境使用启动期临时生成的 JWK。
         */
        private boolean allowGeneratedJwk = false;

        /**
         * 是否允许生产环境使用 `{noop}` 客户端密钥。
         */
        private boolean allowNoopClientSecret = false;

        /**
         * 是否允许生产环境使用 localhost issuer。
         */
        private boolean allowLocalhostIssuer = false;

        /**
         * 是否允许生产环境使用空 JWT 撤销服务。
         */
        private boolean allowNoopJwtRevocationService = false;

        /**
         * 是否允许生产环境在启用互踢时使用空互踢服务。
         */
        private boolean allowNoopKickoutService = false;

        /**
         * 是否允许生产环境使用空审计发布器或不提供审计发布器。
         */
        private boolean allowNoopAuditPublisher = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String[] getProfiles() {
            return profiles.clone();
        }

        public void setProfiles(String[] profiles) {
            this.profiles = profiles == null ? new String[0] : profiles.clone();
        }

        public Boolean getProductionMode() {
            return productionMode;
        }

        public void setProductionMode(Boolean productionMode) {
            this.productionMode = productionMode;
        }

        public boolean isAllowMemoryClientStore() {
            return allowMemoryClientStore;
        }

        public void setAllowMemoryClientStore(boolean allowMemoryClientStore) {
            this.allowMemoryClientStore = allowMemoryClientStore;
        }

        public boolean isAllowMemoryAuthorizationStore() {
            return allowMemoryAuthorizationStore;
        }

        public void setAllowMemoryAuthorizationStore(boolean allowMemoryAuthorizationStore) {
            this.allowMemoryAuthorizationStore = allowMemoryAuthorizationStore;
        }

        public boolean isAllowMemorySessionRegistry() {
            return allowMemorySessionRegistry;
        }

        public void setAllowMemorySessionRegistry(boolean allowMemorySessionRegistry) {
            this.allowMemorySessionRegistry = allowMemorySessionRegistry;
        }

        public boolean isAllowGeneratedJwk() {
            return allowGeneratedJwk;
        }

        public void setAllowGeneratedJwk(boolean allowGeneratedJwk) {
            this.allowGeneratedJwk = allowGeneratedJwk;
        }

        public boolean isAllowNoopClientSecret() {
            return allowNoopClientSecret;
        }

        public void setAllowNoopClientSecret(boolean allowNoopClientSecret) {
            this.allowNoopClientSecret = allowNoopClientSecret;
        }

        public boolean isAllowLocalhostIssuer() {
            return allowLocalhostIssuer;
        }

        public void setAllowLocalhostIssuer(boolean allowLocalhostIssuer) {
            this.allowLocalhostIssuer = allowLocalhostIssuer;
        }

        public boolean isAllowNoopJwtRevocationService() {
            return allowNoopJwtRevocationService;
        }

        public void setAllowNoopJwtRevocationService(boolean allowNoopJwtRevocationService) {
            this.allowNoopJwtRevocationService = allowNoopJwtRevocationService;
        }

        public boolean isAllowNoopKickoutService() {
            return allowNoopKickoutService;
        }

        public void setAllowNoopKickoutService(boolean allowNoopKickoutService) {
            this.allowNoopKickoutService = allowNoopKickoutService;
        }

        public boolean isAllowNoopAuditPublisher() {
            return allowNoopAuditPublisher;
        }

        public void setAllowNoopAuditPublisher(boolean allowNoopAuditPublisher) {
            this.allowNoopAuditPublisher = allowNoopAuditPublisher;
        }
    }

    /**
     * token 模式。
     */
    public enum TokenType {
        /**
         * 自包含 JWT token。
         */
        JWT,
        /**
         * 基于 Redis 存储的引用 token。
         */
        REDIS
    }

    /**
     * OAuth2 客户端仓储模式。
     */
    public enum ClientStoreType {
        /**
         * 内存客户端，仅适合本地开发。
         */
        MEMORY,
        /**
         * Spring Authorization Server JDBC 客户端仓储。
         */
        JDBC,
        /**
         * Redis 客户端仓储。
         *
         * <p>与 token.type=redis 搭配时的推荐值：授权记录持久化而客户端注册信息只在内存里，
         * 会让每次重启都作废全部已签发令牌（授权记录引用的 registeredClientId 在新进程里不存在）。</p>
         */
        REDIS
    }

    /**
     * OAuth2 授权同意记录存储模式。
     */
    public enum ConsentStoreType {
        /** 根据 token/client 配置自动选择。 */
        AUTO,
        /** 本地内存，仅适合开发。 */
        MEMORY,
        /** Spring Authorization Server JDBC 存储。 */
        JDBC,
        /** Redis 存储。 */
        REDIS
    }

    /**
     * 互踢范围。
     */
    public enum Scope {
        /**
         * 仅同一个 OAuth2 client 下互踢。
         */
        CLIENT,
        /**
         * 同一用户在同一个 OAuth2 client 和同一设备下互踢。
         */
        DEVICE,
        /**
         * 同一用户所有 client 全局互踢。
         */
        GLOBAL
    }

    /**
     * JWT 签名密钥共享存储配置（{@code chaos.authorization.jwt.*}）。
     */
    public static class Jwt {

        /**
         * JWK 存储模式：LOCAL 为本地静态/临时密钥，REDIS 为多实例共享 Redis JWK 存储。
         */
        @NotNull(message = "chaos.authorization.jwt.store-type must not be null")
        private JwkStoreType storeType = JwkStoreType.LOCAL;

        /**
         * Redis 共享 JWKSet 存储 key。
         */
        @NotBlank(message = "chaos.authorization.jwt.redis-key must not be blank")
        private String redisKey = "chaos:authorization:jwk:set";

        /**
         * Redis JWK 本地缓存刷新周期。
         */
        @NotNull(message = "chaos.authorization.jwt.cache-ttl must not be null")
        private Duration cacheTtl = Duration.ofMinutes(1);

        public JwkStoreType getStoreType() {
            return storeType;
        }

        public void setStoreType(JwkStoreType storeType) {
            this.storeType = storeType == null ? JwkStoreType.LOCAL : storeType;
        }

        public String getRedisKey() {
            return redisKey;
        }

        public void setRedisKey(String redisKey) {
            this.redisKey = (redisKey == null || redisKey.isBlank()) ? "chaos:authorization:jwk:set" : redisKey;
        }

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl == null ? Duration.ofMinutes(1) : cacheTtl;
        }
    }

    /**
     * 短信验证码存储与可选发码端点配置。
     */
    public static class Sms {

        /**
         * 是否启用内置短信验证码存储与校验服务；提供 {@code SmsSender} Bean 时也会自动激活。
         */
        private boolean enabled = false;

        /**
         * 是否暴露内置短信验证码发送 HTTP 接口（默认关闭）。
         */
        private boolean sendEndpointEnabled = false;

        /**
         * 短信验证码发送接口路径。
         */
        @NotBlank(message = "chaos.authorization.sms.send-path must not be blank")
        private String sendPath = "/api/v1/auth/sms/send";

        /**
         * 随机生成的数字验证码位数（最少 4 位）。
         */
        @Min(value = 4, message = "chaos.authorization.sms.code-length must be at least 4")
        private int codeLength = 6;

        /**
         * 短信验证码有效期。
         */
        @NotNull(message = "chaos.authorization.sms.ttl must not be null")
        private Duration ttl = Duration.ofMinutes(5);

        /**
         * 同一租户 + 手机号的最小重发间隔冷却时长。
         */
        @NotNull(message = "chaos.authorization.sms.send-cooldown must not be null")
        private Duration sendCooldown = Duration.ofSeconds(60);

        /**
         * 发送短信前是否强制要求通过图形验证码挑战。
         */
        private boolean requireCaptcha = false;

        /**
         * Redis 短信验证码存储 key 前缀。
         */
        @NotBlank(message = "chaos.authorization.sms.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:sms-code";

        /**
         * 本地内存短信验证码存储最大条目数。
         */
        @Min(value = 1, message = "chaos.authorization.sms.max-local-entries must be positive")
        private int maxLocalEntries = 10_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isSendEndpointEnabled() {
            return sendEndpointEnabled;
        }

        public void setSendEndpointEnabled(boolean sendEndpointEnabled) {
            this.sendEndpointEnabled = sendEndpointEnabled;
        }

        public String getSendPath() {
            return sendPath;
        }

        public void setSendPath(String sendPath) {
            this.sendPath = (sendPath == null || sendPath.isBlank()) ? "/api/v1/auth/sms/send" : sendPath;
        }

        public int getCodeLength() {
            return codeLength;
        }

        public void setCodeLength(int codeLength) {
            this.codeLength = codeLength;
        }

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl == null ? Duration.ofMinutes(5) : ttl;
        }

        public Duration getSendCooldown() {
            return sendCooldown;
        }

        public void setSendCooldown(Duration sendCooldown) {
            this.sendCooldown = sendCooldown == null ? Duration.ofSeconds(60) : sendCooldown;
        }

        public boolean isRequireCaptcha() {
            return requireCaptcha;
        }

        public void setRequireCaptcha(boolean requireCaptcha) {
            this.requireCaptcha = requireCaptcha;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = (redisKeyPrefix == null || redisKeyPrefix.isBlank())
                    ? "chaos:authorization:sms-code"
                    : redisKeyPrefix;
        }

        public int getMaxLocalEntries() {
            return maxLocalEntries;
        }

        public void setMaxLocalEntries(int maxLocalEntries) {
            this.maxLocalEntries = maxLocalEntries;
        }
    }

    /**
     * 授权会话管理 Actuator 端点配置。
     */
    public static class SessionEndpoint {

        /**
         * 是否暴露 {@code chaosAuthSessions} Actuator 会话查询与强制下线端点，默认关闭。
         */
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /**
     * JWK 密钥存储模式。
     */
    public enum JwkStoreType {
        /**
         * 本地 PEM 文件或启动生成密钥。
         */
        LOCAL,
        /**
         * 基于 Redis 的多实例共享 JWK 集合。
         */
        REDIS
    }

    /**
     * 授权会话索引类型。
     */
    public enum SessionRegistryType {
        /**
         * 自动选择，有 RedisTemplate 时使用 Redis，否则使用本地内存。
         */
        AUTO,
        /**
         * 本地内存索引，仅适合单实例。
         */
        MEMORY,
        /**
         * Redis 索引，适合生产多实例。
         */
        REDIS
    }

    /**
     * 认证端点配额配置。
     *
     * <p>客户端 IP 按 {@code chaos.authorization.trusted-proxies}（未配置时 {@code chaos.web.forwarding.trusted-proxies}）
     * 解析；部署在负载均衡后却没有配置可信代理时，所有请求的 IP 都是代理地址，按 IP 的配额会退化为全站共享配额。
     * 每个维度的 {@code limit <= 0} 表示关闭该维度。</p>
     */
    public static class RateLimit {

        /**
         * 是否启用认证端点配额。
         */
        private boolean enabled = true;

        /**
         * 限流后端故障（例如 Redis 不可用）时是否放行；默认放行并记录告警，避免限流组件故障导致全员无法登录。
         */
        private boolean failOpen = true;

        /**
         * 未注册 RateLimiter Bean 且存在 StringRedisTemplate 时，Redis 计数 key 的前缀。
         */
        @NotBlank(message = "chaos.authorization.rate-limit.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:rate-limit";

        /**
         * 退化为本地内存限流时最多保留的计数 key 数。
         */
        @Min(value = 1, message = "chaos.authorization.rate-limit.max-local-keys must be positive")
        private int maxLocalKeys = 100_000;

        /**
         * 短信验证码发送配额（只作用于内置发码端点）。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.sms-send must not be null")
        private SmsSendRateLimit smsSend = new SmsSendRateLimit();

        /**
         * 登录（token 端点自定义 grant_type）配额。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.login must not be null")
        private LoginRateLimit login = new LoginRateLimit();

        /**
         * 图形验证码创建配额。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.captcha must not be null")
        private CaptchaRateLimit captcha = new CaptchaRateLimit();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isFailOpen() {
            return failOpen;
        }

        public void setFailOpen(boolean failOpen) {
            this.failOpen = failOpen;
        }

        public String getRedisKeyPrefix() {
            return redisKeyPrefix;
        }

        public void setRedisKeyPrefix(String redisKeyPrefix) {
            this.redisKeyPrefix = redisKeyPrefix;
        }

        public int getMaxLocalKeys() {
            return maxLocalKeys;
        }

        public void setMaxLocalKeys(int maxLocalKeys) {
            this.maxLocalKeys = maxLocalKeys;
        }

        public SmsSendRateLimit getSmsSend() {
            return smsSend;
        }

        public void setSmsSend(SmsSendRateLimit smsSend) {
            this.smsSend = smsSend == null ? new SmsSendRateLimit() : smsSend;
        }

        public LoginRateLimit getLogin() {
            return login;
        }

        public void setLogin(LoginRateLimit login) {
            this.login = login == null ? new LoginRateLimit() : login;
        }

        public CaptchaRateLimit getCaptcha() {
            return captcha;
        }

        public void setCaptcha(CaptchaRateLimit captcha) {
            this.captcha = captcha == null ? new CaptchaRateLimit() : captcha;
        }
    }

    /**
     * 单个限流维度：窗口内最多 {@code limit} 次，{@code limit <= 0} 表示关闭。
     */
    public static class Quota {

        /**
         * 窗口内允许的次数，小于等于 0 表示关闭该维度。
         */
        private int limit;

        /**
         * 统计窗口。
         */
        @NotNull(message = "chaos.authorization.rate-limit.*.window must not be null")
        private Duration window = Duration.ofMinutes(1);

        /**
         * 创建关闭状态的配额。
         */
        public Quota() {
        }

        /**
         * 创建指定次数与窗口的配额。
         *
         * @param limit 窗口内次数
         * @param window 统计窗口
         */
        public Quota(int limit, Duration window) {
            this.limit = limit;
            this.window = window;
        }

        /**
         * 是否启用该维度。
         */
        public boolean isActive() {
            return limit > 0 && window != null && !window.isZero() && !window.isNegative();
        }

        public int getLimit() {
            return limit;
        }

        public void setLimit(int limit) {
            this.limit = limit;
        }

        public Duration getWindow() {
            return window;
        }

        public void setWindow(Duration window) {
            this.window = window;
        }
    }

    /**
     * 短信验证码发送配额。
     */
    public static class SmsSendRateLimit {

        /**
         * 单个客户端 IP 的发送次数，默认每分钟 10 次。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.sms-send.per-ip must not be null")
        private Quota perIp = new Quota(10, Duration.ofMinutes(1));

        /**
         * 单个手机号的发送次数，默认每小时 10 次（另有 {@code chaos.authorization.sms.send-cooldown} 重发冷却）。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.sms-send.per-mobile must not be null")
        private Quota perMobile = new Quota(10, Duration.ofHours(1));

        /**
         * 全站发送总量，默认每分钟 1000 条，防止短信费用被刷爆；按业务量调整或设为 0 关闭。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.sms-send.global must not be null")
        private Quota global = new Quota(1000, Duration.ofMinutes(1));

        public Quota getPerIp() {
            return perIp;
        }

        public void setPerIp(Quota perIp) {
            this.perIp = perIp == null ? new Quota() : perIp;
        }

        public Quota getPerMobile() {
            return perMobile;
        }

        public void setPerMobile(Quota perMobile) {
            this.perMobile = perMobile == null ? new Quota() : perMobile;
        }

        public Quota getGlobal() {
            return global;
        }

        public void setGlobal(Quota global) {
            this.global = global == null ? new Quota() : global;
        }
    }

    /**
     * 登录配额。
     */
    public static class LoginRateLimit {

        /**
         * 受配额约束的 grant_type，默认 password 与 sms_code。
         */
        private List<String> grantTypes = new ArrayList<>(List.of("password", "sms_code"));

        /**
         * 单个客户端 IP 的登录请求次数，默认每分钟 60 次。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.login.per-ip must not be null")
        private Quota perIp = new Quota(60, Duration.ofMinutes(1));

        /**
         * 全站登录请求总量，默认关闭：全局登录配额本身可被攻击者耗尽而拒绝所有正常用户，按容量规划谨慎开启。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.login.global must not be null")
        private Quota global = new Quota(0, Duration.ofMinutes(1));

        public List<String> getGrantTypes() {
            return grantTypes;
        }

        public void setGrantTypes(List<String> grantTypes) {
            this.grantTypes = grantTypes == null ? new ArrayList<>() : new ArrayList<>(grantTypes);
        }

        public Quota getPerIp() {
            return perIp;
        }

        public void setPerIp(Quota perIp) {
            this.perIp = perIp == null ? new Quota() : perIp;
        }

        public Quota getGlobal() {
            return global;
        }

        public void setGlobal(Quota global) {
            this.global = global == null ? new Quota() : global;
        }
    }

    /**
     * 图形验证码创建配额。
     */
    public static class CaptchaRateLimit {

        /**
         * 单个客户端 IP 的创建次数，默认每分钟 30 次。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.captcha.per-ip must not be null")
        private Quota perIp = new Quota(30, Duration.ofMinutes(1));

        /**
         * 全站创建总量，默认关闭。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.captcha.global must not be null")
        private Quota global = new Quota(0, Duration.ofMinutes(1));

        public Quota getPerIp() {
            return perIp;
        }

        public void setPerIp(Quota perIp) {
            this.perIp = perIp == null ? new Quota() : perIp;
        }

        public Quota getGlobal() {
            return global;
        }

        public void setGlobal(Quota global) {
            this.global = global == null ? new Quota() : global;
        }
    }
}
