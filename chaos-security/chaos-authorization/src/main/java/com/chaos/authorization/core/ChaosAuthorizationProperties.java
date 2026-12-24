package com.chaos.authorization.core;

import com.chaos.authorization.ratelimit.RateQuota;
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
     * 短信验证码存储与可选发码端点配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.sms must not be null")
    private Sms sms = new Sms();

    /**
     * 邮箱验证码存储、可选发码端点与 SMTP 邮件内容配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.email must not be null")
    private Email email = new Email();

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

    /**
     * 统一登录页地址。浏览器未登录就访问授权端点（{@code /oauth2/authorize}）时带到这里，并用
     * {@code login-page-return-parameter} 指定的参数带上原授权地址（只含本服务内的路径与查询串）。
     * 为空时不配置登录入口，保持原有行为。以 {@code /} 开头的本站路径会自动加入默认过滤器链的放行名单。
     */
    private String loginPage = "";

    /**
     * 带到统一登录页时，原授权地址使用的查询参数名。
     */
    @NotBlank(message = "chaos.authorization.login-page-return-parameter must not be blank")
    private String loginPageReturnParameter = "return_to";

    /**
     * 自定义授权确认页地址。为空时使用 Spring Authorization Server 自带的确认页。
     * 确认页收到 {@code client_id}、{@code scope}、{@code state} 三个查询参数，确认后把表单提交回授权端点。
     */
    private String consentPage = "";

    /**
     * 授权码流程（{@code grant_type=authorization_code}）配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.authorization-code must not be null")
    private AuthorizationCode authorizationCode = new AuthorizationCode();

    /**
     * 令牌内省端点配置。
     */
    @Valid
    @NotNull(message = "chaos.authorization.introspection must not be null")
    private Introspection introspection = new Introspection();

    /**
     * OIDC 配置：用户信息端点与后端通道登出。
     */
    @Valid
    @NotNull(message = "chaos.authorization.oidc must not be null")
    private Oidc oidc = new Oidc();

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

    public Sms getSms() {
        return sms;
    }

    public void setSms(Sms sms) {
        this.sms = sms == null ? new Sms() : sms;
    }

    public Email getEmail() {
        return email;
    }

    public void setEmail(Email email) {
        this.email = email == null ? new Email() : email;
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

    public String getLoginPage() {
        return loginPage;
    }

    public void setLoginPage(String loginPage) {
        this.loginPage = loginPage == null ? "" : loginPage.trim();
    }

    public String getLoginPageReturnParameter() {
        return loginPageReturnParameter;
    }

    public void setLoginPageReturnParameter(String loginPageReturnParameter) {
        this.loginPageReturnParameter = loginPageReturnParameter;
    }

    public String getConsentPage() {
        return consentPage;
    }

    public void setConsentPage(String consentPage) {
        this.consentPage = consentPage == null ? "" : consentPage.trim();
    }

    public AuthorizationCode getAuthorizationCode() {
        return authorizationCode;
    }

    public void setAuthorizationCode(AuthorizationCode authorizationCode) {
        this.authorizationCode = authorizationCode == null ? new AuthorizationCode() : authorizationCode;
    }

    public Introspection getIntrospection() {
        return introspection;
    }

    public void setIntrospection(Introspection introspection) {
        this.introspection = introspection == null ? new Introspection() : introspection;
    }

    public Oidc getOidc() {
        return oidc;
    }

    public void setOidc(Oidc oidc) {
        this.oidc = oidc == null ? new Oidc() : oidc;
    }

    /**
     * 判断是否启用基于 Redis 的集群共享 JWK 存储（{@code chaos.authorization.jwk.store-type=redis}）。
     */
    public boolean usesRedisJwkStore() {
        return jwk.getStoreType() == JwkStoreType.REDIS;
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
         * 是否同时按不含租户的全局账号键（a:&lt;登录名&gt;）计数，默认开启。
         *
         * <p>开启时任一租户下的失败都会累计到同一个登录名上，防止攻击者每次换一个租户值绕过锁定；
         * 代价是登录名只在租户内唯一时，所有租户的同名账号会被一起锁住。多租户 IAM 应关闭它，
         * 并确保业务身份服务拒绝不存在的租户。</p>
         */
        private boolean globalAccountLockEnabled = true;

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

        public boolean isGlobalAccountLockEnabled() {
            return globalAccountLockEnabled;
        }

        public void setGlobalAccountLockEnabled(boolean globalAccountLockEnabled) {
            this.globalAccountLockEnabled = globalAccountLockEnabled;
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
         * 是否注册用户名密码登录处理器（{@code grant_type=password}）。客户端在 registrations.*.grant-types
         * 中声明 password 后才能使用。
         */
        private boolean defaultPasswordEnabled = true;

        /**
         * 是否注册手机号验证码登录处理器（{@code grant_type=sms_code}）。客户端在 registrations.*.grant-types
         * 中声明 sms_code 后才能使用。
         */
        private boolean defaultSmsEnabled = true;

        /**
         * 是否注册邮箱验证码登录处理器（{@code grant_type=email_code}）。与 password 一样默认注册，客户端在
         * registrations.*.grant-types 中声明 email_code 后才能使用；声明了时 ChaosAuthorizationUserService 必须实现 loadByEmail。
         */
        private boolean defaultEmailEnabled = true;

        public boolean isDefaultEmailEnabled() {
            return defaultEmailEnabled;
        }

        public void setDefaultEmailEnabled(boolean defaultEmailEnabled) {
            this.defaultEmailEnabled = defaultEmailEnabled;
        }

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
        @NotNull(message = "chaos.authorization.jwk.previous-public-keys must not be null")
        private List<@Valid PreviousKey> previousPublicKeys = new ArrayList<>();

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
         * Redis JWK 在线轮换时新签名密钥的启用延迟；为空时取 {@code cache-ttl} 加 30 秒。
         *
         * <p>轮换分两步：新密钥立即写入 Redis 并通过 {@code /oauth2/jwks} 发布（只用于验签），延迟到期后才用于签发。
         * 延迟必须覆盖其他实例的本地 JWK 缓存（{@code cache-ttl}）与资源服务对未知 kid 的 JWKS 拉取节流（30 秒），
         * 否则新 token 在资源服务拿到新公钥之前会被判为签名无效。新密钥启用后，旧签名私钥在下一次加载时退化为公钥。</p>
         *
         * <p>轮换期间集合中有两把私钥，2.0.0 及更早版本的实例会签发失败：所有实例升级完成后再轮换。</p>
         */
        private Duration rotationActivationDelay;

        /**
         * Redis JWK 存储的 AES-256-GCM 加密密钥（store-type=redis 时生效）。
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

        public Duration getRotationActivationDelay() {
            return rotationActivationDelay;
        }

        public void setRotationActivationDelay(Duration rotationActivationDelay) {
            this.rotationActivationDelay = rotationActivationDelay;
        }

        /**
         * 实际生效的轮换启用延迟：未配置时为 {@code cache-ttl + 30s}。
         *
         * @return 启用延迟，不为 {@code null}
         */
        public Duration effectiveRotationActivationDelay() {
            if (rotationActivationDelay != null && !rotationActivationDelay.isNegative()) {
                return rotationActivationDelay;
            }
            return cacheTtl.plusSeconds(30);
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
        @NotNull(message = "chaos.authorization.client.registrations must not be null")
        private Map<String, @Valid ClientRegistration> registrations = new LinkedHashMap<>();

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

        /**
         * 该客户端调用邮箱发码接口时的配置，未配置的项使用 chaos.authorization.email.*。
         */
        @Valid
        @NotNull(message = "chaos.authorization.client.registrations.*.email must not be null")
        private ClientEmailCode email = new ClientEmailCode();

        /**
         * 该客户端调用短信发码接口时的配置，未配置的项使用 chaos.authorization.sms.*。
         */
        @Valid
        @NotNull(message = "chaos.authorization.client.registrations.*.sms must not be null")
        private ClientSmsCode sms = new ClientSmsCode();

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

        public ClientEmailCode getEmail() {
            return email;
        }

        public void setEmail(ClientEmailCode email) {
            this.email = email == null ? new ClientEmailCode() : email;
        }

        public ClientSmsCode getSms() {
            return sms;
        }

        public void setSms(ClientSmsCode sms) {
            this.sms = sms == null ? new ClientSmsCode() : sms;
        }
    }

    /**
     * 单个客户端的邮箱验证码配置（4.3.0+），写入客户端的 ClientSettings，随客户端一起持久化。
     */
    public static class ClientEmailCode {

        /**
         * 该客户端发码前是否要求图形验证码；未配置时使用 chaos.authorization.email.require-captcha。
         * 客户端后端已做人机校验时可关闭。
         */
        private Boolean requireCaptcha;

        /**
         * 该客户端验证码邮件的发件人；未配置时使用 chaos.authorization.email.from，再没有则用 spring.mail.username。
         */
        private String from;

        /**
         * 该客户端验证码邮件的主题模板；未配置时使用 chaos.authorization.email.subject。
         */
        private String subject;

        /**
         * 该客户端验证码邮件的正文模板（占位符同全局配置）；未配置时使用 chaos.authorization.email.text-template。
         */
        private String textTemplate;

        public Boolean getRequireCaptcha() {
            return requireCaptcha;
        }

        public void setRequireCaptcha(Boolean requireCaptcha) {
            this.requireCaptcha = requireCaptcha;
        }

        public String getFrom() {
            return from;
        }

        public void setFrom(String from) {
            this.from = from;
        }

        public String getSubject() {
            return subject;
        }

        public void setSubject(String subject) {
            this.subject = subject;
        }

        public String getTextTemplate() {
            return textTemplate;
        }

        public void setTextTemplate(String textTemplate) {
            this.textTemplate = textTemplate;
        }
    }

    /**
     * 单个客户端的短信验证码配置（4.3.0+），写入客户端的 ClientSettings，随客户端一起持久化。
     */
    public static class ClientSmsCode {

        /**
         * 该客户端发码前是否要求图形验证码；未配置时使用 chaos.authorization.sms.require-captcha。
         */
        private Boolean requireCaptcha;

        public Boolean getRequireCaptcha() {
            return requireCaptcha;
        }

        public void setRequireCaptcha(Boolean requireCaptcha) {
            this.requireCaptcha = requireCaptcha;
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
     * 邮箱验证码存储、可选发码端点与 SMTP 邮件内容配置。
     *
     * @since 4.3.0
     */
    public static class Email {

        /**
         * 邮箱验证码发送接口路径。
         */
        @NotBlank(message = "chaos.authorization.email.send-path must not be blank")
        private String sendPath = "/api/v1/auth/email/send";

        /**
         * 随机生成的数字验证码位数（最少 4 位）。
         */
        @Min(value = 4, message = "chaos.authorization.email.code-length must be at least 4")
        private int codeLength = 6;

        /**
         * 邮箱验证码有效期。
         */
        @NotNull(message = "chaos.authorization.email.ttl must not be null")
        private Duration ttl = Duration.ofMinutes(5);

        /**
         * 同一邮箱的最小重发间隔。
         */
        @NotNull(message = "chaos.authorization.email.send-cooldown must not be null")
        private Duration sendCooldown = Duration.ofSeconds(60);

        /**
         * 发送邮件前是否要求通过图形验证码；默认开启，防止发码接口被用来批量发信。开启时必须同时开启 chaos.authorization.captcha.enabled。
         */
        private boolean requireCaptcha = true;

        /**
         * Redis 邮箱验证码存储 key 前缀。
         */
        @NotBlank(message = "chaos.authorization.email.redis-key-prefix must not be blank")
        private String redisKeyPrefix = "chaos:authorization:email-code";

        /**
         * 本地内存邮箱验证码存储最大条目数。
         */
        @Min(value = 1, message = "chaos.authorization.email.max-local-entries must be positive")
        private int maxLocalEntries = 10_000;

        /**
         * 发件人地址（所有客户端的默认值）；为空时使用 spring.mail.username，即 SMTP 登录账号。
         */
        private String from;

        /**
         * 内置 SMTP 投递的邮件主题模板，支持占位符 {code}、{minutes}、{tenant}。
         */
        @NotBlank(message = "chaos.authorization.email.subject must not be blank")
        private String subject = "登录验证码";

        /**
         * 内置 SMTP 投递的纯文本正文模板，支持占位符 {code}、{minutes}、{tenant}。
         */
        @NotBlank(message = "chaos.authorization.email.text-template must not be blank")
        private String textTemplate = "您的登录验证码是 {code}，{minutes} 分钟内有效。如非本人操作，请忽略本邮件。";

        public String getSendPath() {
            return sendPath;
        }

        public void setSendPath(String sendPath) {
            this.sendPath = sendPath;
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
            this.ttl = ttl;
        }

        public Duration getSendCooldown() {
            return sendCooldown;
        }

        public void setSendCooldown(Duration sendCooldown) {
            this.sendCooldown = sendCooldown;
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
            this.redisKeyPrefix = redisKeyPrefix;
        }

        public int getMaxLocalEntries() {
            return maxLocalEntries;
        }

        public void setMaxLocalEntries(int maxLocalEntries) {
            this.maxLocalEntries = maxLocalEntries;
        }

        public String getFrom() {
            return from;
        }

        public void setFrom(String from) {
            this.from = from;
        }

        public String getSubject() {
            return subject;
        }

        public void setSubject(String subject) {
            this.subject = subject;
        }

        public String getTextTemplate() {
            return textTemplate;
        }

        public void setTextTemplate(String textTemplate) {
            this.textTemplate = textTemplate;
        }
    }

    /**
     * 短信验证码存储与可选发码端点配置。
     */
    public static class Sms {

        /**
         * 4.3.0 起没有作用：短信验证码服务与 password 一样始终注册，客户端在 grant-types 中声明 sms_code 即可使用。
         */
        private boolean enabled = false;

        /**
         * 短信发码接口是否接受不带客户端凭据的匿名请求（默认 {@code true}，兼容 4.3.0 之前的调用方式）。
         * 建议关闭：关闭后调用方必须像令牌端点一样用 client_secret_basic / client_secret_post 认证，
         * 且客户端声明了 sms_code，发码按该客户端的配置执行。
         */
        private boolean allowAnonymousSend = true;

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

        /**
         * 已废弃，没有作用。
         *
         * @return 配置值
         * @deprecated 4.3.0 起短信验证码服务始终注册，由客户端 grant-types 决定能否使用
         */
        @Deprecated(since = "4.3.0")
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * 已废弃，没有作用。
         *
         * @param enabled 配置值
         * @deprecated 4.3.0 起短信验证码服务始终注册，由客户端 grant-types 决定能否使用
         */
        @Deprecated(since = "4.3.0")
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isAllowAnonymousSend() {
            return allowAnonymousSend;
        }

        public void setAllowAnonymousSend(boolean allowAnonymousSend) {
            this.allowAnonymousSend = allowAnonymousSend;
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
     * 授权码流程配置。
     *
     * <p>授权码换出的令牌总是登记到会话索引并写登录审计，这里只控制是否参与互踢。</p>
     */
    public static class AuthorizationCode {

        /**
         * 授权码换出令牌后是否按 {@code chaos.authorization.kickout} 的范围踢掉该用户的旧会话，默认不踢。
         * 单点登录下同一个用户会依次登录多个应用，开启前确认互踢范围不会让这些应用互相踢下线。
         */
        private boolean kickoutEnabled = false;

        public boolean isKickoutEnabled() {
            return kickoutEnabled;
        }

        public void setKickoutEnabled(boolean kickoutEnabled) {
            this.kickoutEnabled = kickoutEnabled;
        }
    }

    /**
     * 令牌内省端点配置。
     */
    public static class Introspection {

        /**
         * 调用内省端点的客户端必须拥有的作用域。为空时不限制，任何通过认证的客户端都能内省。
         * 内省结果里有用户、租户、角色与权限，建议只给资源服务器、网关的客户端分配该作用域。
         */
        private String requiredScope = "";

        public String getRequiredScope() {
            return requiredScope;
        }

        public void setRequiredScope(String requiredScope) {
            this.requiredScope = requiredScope == null ? "" : requiredScope.trim();
        }
    }

    /**
     * OIDC 配置。
     */
    public static class Oidc {

        /**
         * 是否让 {@code /userinfo} 端点可用：为它配置访问令牌校验，并按登录用户返回 claims。
         * 默认关闭，关闭时该端点与之前一样对所有请求返回 401。
         */
        private boolean userInfoEnabled = false;

        /**
         * 后端通道登出配置。
         */
        @Valid
        @NotNull(message = "chaos.authorization.oidc.back-channel-logout must not be null")
        private BackChannelLogout backChannelLogout = new BackChannelLogout();

        public boolean isUserInfoEnabled() {
            return userInfoEnabled;
        }

        public void setUserInfoEnabled(boolean userInfoEnabled) {
            this.userInfoEnabled = userInfoEnabled;
        }

        public BackChannelLogout getBackChannelLogout() {
            return backChannelLogout;
        }

        public void setBackChannelLogout(BackChannelLogout backChannelLogout) {
            this.backChannelLogout = backChannelLogout == null ? new BackChannelLogout() : backChannelLogout;
        }
    }

    /**
     * 后端通道登出（OpenID Connect Back-Channel Logout 1.0）配置。
     */
    public static class BackChannelLogout {

        /**
         * 是否启用后端通道登出通知，默认关闭。启用后统一登录会话结束时，向登记了登出通知地址的客户端发送
         * {@code logout_token}。
         */
        private boolean enabled = false;

        /**
         * 单次登出通知的连接与响应超时。
         */
        @NotNull(message = "chaos.authorization.oidc.back-channel-logout.request-timeout must not be null")
        private Duration requestTimeout = Duration.ofSeconds(5);

        /**
         * {@code logout_token} 的有效期。
         */
        @NotNull(message = "chaos.authorization.oidc.back-channel-logout.logout-token-ttl must not be null")
        private Duration logoutTokenTtl = Duration.ofMinutes(2);

        /**
         * 发送通知后是否同时撤销这些客户端在该会话下拿到的令牌，默认不撤销，由客户端收到通知后自行处理。
         */
        private boolean revokeAuthorizations = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getRequestTimeout() {
            return requestTimeout;
        }

        public void setRequestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
        }

        public Duration getLogoutTokenTtl() {
            return logoutTokenTtl;
        }

        public void setLogoutTokenTtl(Duration logoutTokenTtl) {
            this.logoutTokenTtl = logoutTokenTtl;
        }

        public boolean isRevokeAuthorizations() {
            return revokeAuthorizations;
        }

        public void setRevokeAuthorizations(boolean revokeAuthorizations) {
            this.revokeAuthorizations = revokeAuthorizations;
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
     * <p>客户端 IP 按 {@code chaos.web.forwarding.trusted-proxies} 解析；部署在负载均衡后却没有配置可信代理时，所有请求的 IP 都是代理地址，按 IP 的配额会退化为全站共享配额。
     * 每个维度写成一行 {@code <次数>/<窗口>}（例如 {@code 10/1m}），{@code 0} 表示关闭该维度。</p>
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
         * 可以用 {@code user_ip} 参数代终端用户上报 IP 的客户端 ID。名单内的客户端（通常是代用户调用令牌端点的
         * 业务系统后端）传入的 {@code user_ip} 会作为登录 IP，用于按 IP 的配额、登录上下文与审计；
         * 名单外的客户端传入时忽略。为空时令牌端点不接受 {@code user_ip}。
         */
        private List<String> userIpTrustedClients = new ArrayList<>();

        /**
         * 短信验证码发送配额（只作用于内置发码端点）。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.sms-send must not be null")
        private SmsSendRateLimit smsSend = new SmsSendRateLimit();

        /**
         * 邮箱验证码发送配额（只作用于内置发码端点）。
         */
        @Valid
        @NotNull(message = "chaos.authorization.rate-limit.email-send must not be null")
        private EmailSendRateLimit emailSend = new EmailSendRateLimit();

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

        public List<String> getUserIpTrustedClients() {
            return userIpTrustedClients;
        }

        public void setUserIpTrustedClients(List<String> userIpTrustedClients) {
            this.userIpTrustedClients = userIpTrustedClients == null ? new ArrayList<>() : userIpTrustedClients;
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

        public EmailSendRateLimit getEmailSend() {
            return emailSend;
        }

        public void setEmailSend(EmailSendRateLimit emailSend) {
            this.emailSend = emailSend == null ? new EmailSendRateLimit() : emailSend;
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
     * 短信验证码发送配额。
     */
    public static class SmsSendRateLimit {

        /**
         * 单个客户端 IP 的发送配额，格式 {@code <次数>/<窗口>}，默认 {@code 10/1m}；{@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.sms-send.per-ip must not be null")
        private RateQuota perIp = new RateQuota(10, Duration.ofMinutes(1));

        /**
         * 单个手机号的发送配额，默认 {@code 10/1h}（另有 {@code chaos.authorization.sms.send-cooldown} 重发冷却）；{@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.sms-send.per-mobile must not be null")
        private RateQuota perMobile = new RateQuota(10, Duration.ofHours(1));

        /**
         * 全站发送配额，默认 {@code 1000/1m}，防止短信费用被刷爆；按业务量调整或设为 {@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.sms-send.global must not be null")
        private RateQuota global = new RateQuota(1000, Duration.ofMinutes(1));

        public RateQuota getPerIp() {
            return perIp;
        }

        public void setPerIp(RateQuota perIp) {
            this.perIp = perIp == null ? RateQuota.UNLIMITED : perIp;
        }

        public RateQuota getPerMobile() {
            return perMobile;
        }

        public void setPerMobile(RateQuota perMobile) {
            this.perMobile = perMobile == null ? RateQuota.UNLIMITED : perMobile;
        }

        public RateQuota getGlobal() {
            return global;
        }

        public void setGlobal(RateQuota global) {
            this.global = global == null ? RateQuota.UNLIMITED : global;
        }
    }

    /**
     * 邮箱验证码发送配额。
     *
     * @since 4.3.0
     */
    public static class EmailSendRateLimit {

        /**
         * 单个客户端 IP 的发送配额，格式 {@code <次数>/<窗口>}，默认 {@code 10/1m}；{@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.email-send.per-ip must not be null")
        private RateQuota perIp = new RateQuota(10, Duration.ofMinutes(1));

        /**
         * 单个邮箱的发送配额，默认 {@code 10/1h}（另有 {@code chaos.authorization.email.send-cooldown} 重发冷却）；{@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.email-send.per-email must not be null")
        private RateQuota perEmail = new RateQuota(10, Duration.ofHours(1));

        /**
         * 全站发送配额，默认 {@code 1000/1m}，防止发信账号被刷到限额或进入垃圾邮件名单；{@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.email-send.global must not be null")
        private RateQuota global = new RateQuota(1000, Duration.ofMinutes(1));

        public RateQuota getPerIp() {
            return perIp;
        }

        public void setPerIp(RateQuota perIp) {
            this.perIp = perIp == null ? RateQuota.UNLIMITED : perIp;
        }

        public RateQuota getPerEmail() {
            return perEmail;
        }

        public void setPerEmail(RateQuota perEmail) {
            this.perEmail = perEmail == null ? RateQuota.UNLIMITED : perEmail;
        }

        public RateQuota getGlobal() {
            return global;
        }

        public void setGlobal(RateQuota global) {
            this.global = global == null ? RateQuota.UNLIMITED : global;
        }
    }

    /**
     * 登录配额。
     */
    public static class LoginRateLimit {

        /**
         * 受配额约束的 grant_type，默认包含全部内置登录方式与两步验证。
         */
        private List<String> grantTypes = new ArrayList<>(List.of(
                "password", "sms_code", "email_code", "external", "mfa"));

        /**
         * 单个客户端 IP 的登录请求配额，格式 {@code <次数>/<窗口>}，默认 {@code 60/1m}；{@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.login.per-ip must not be null")
        private RateQuota perIp = new RateQuota(60, Duration.ofMinutes(1));

        /**
         * 全站登录请求配额（如 {@code 5000/1m}），默认 {@code 0} 关闭：全局登录配额本身可被攻击者耗尽而拒绝所有正常用户，按容量规划谨慎开启。
         */
        @NotNull(message = "chaos.authorization.rate-limit.login.global must not be null")
        private RateQuota global = new RateQuota(0, Duration.ofMinutes(1));

        public List<String> getGrantTypes() {
            return grantTypes;
        }

        public void setGrantTypes(List<String> grantTypes) {
            this.grantTypes = grantTypes == null ? new ArrayList<>() : new ArrayList<>(grantTypes);
        }

        public RateQuota getPerIp() {
            return perIp;
        }

        public void setPerIp(RateQuota perIp) {
            this.perIp = perIp == null ? RateQuota.UNLIMITED : perIp;
        }

        public RateQuota getGlobal() {
            return global;
        }

        public void setGlobal(RateQuota global) {
            this.global = global == null ? RateQuota.UNLIMITED : global;
        }
    }

    /**
     * 图形验证码创建配额。
     */
    public static class CaptchaRateLimit {

        /**
         * 单个客户端 IP 的创建配额，格式 {@code <次数>/<窗口>}，默认 {@code 30/1m}；{@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.captcha.per-ip must not be null")
        private RateQuota perIp = new RateQuota(30, Duration.ofMinutes(1));

        /**
         * 全站创建配额（如 {@code 2000/1m}），默认 {@code 0} 关闭。
         */
        @NotNull(message = "chaos.authorization.rate-limit.captcha.global must not be null")
        private RateQuota global = new RateQuota(0, Duration.ofMinutes(1));

        public RateQuota getPerIp() {
            return perIp;
        }

        public void setPerIp(RateQuota perIp) {
            this.perIp = perIp == null ? RateQuota.UNLIMITED : perIp;
        }

        public RateQuota getGlobal() {
            return global;
        }

        public void setGlobal(RateQuota global) {
            this.global = global == null ? RateQuota.UNLIMITED : global;
        }
    }
}
