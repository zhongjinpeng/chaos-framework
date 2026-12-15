package com.chaos.gateway.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 网关与 Servlet / WebFlux 资源服务共用配置键的运行参数。
 *
 * <p>不是 {@code @ConfigurationProperties}：鉴权开关读 {@code chaos.security.enabled}，令牌校验读
 * {@code chaos.security.token.*} 与 Spring Boot 标准的 {@code spring.security.oauth2.resourceserver.*}，
 * 可信代理读 {@code chaos.web.forwarding.trusted-proxies}，由自动装配组装后挂在 {@link ChaosGatewayProperties#shared()} 上。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
public class GatewaySharedSettings {

    /**
     * 是否启用网关鉴权（{@code chaos.security.enabled}）。
     */
    private boolean authEnabled = true;

    /**
     * 令牌校验模式（{@code chaos.security.token.type}）。
     */
    private TokenType tokenType = TokenType.JWT;

    /**
     * 可信反向代理地址（精确 IP 或 CIDR，{@code chaos.web.forwarding.trusted-proxies}）。
     *
     * <p>只有请求的直连地址命中该列表时才会解析 {@code X-Forwarded-For}/{@code X-Real-IP}；
     * 默认为空，表示网关直接暴露在公网，任何转发头都不可信，避免客户端伪造 IP 绕过黑名单和限流。</p>
     */
    private List<String> trustedProxies = new ArrayList<>();

    private Jwt jwt = new Jwt();

    private OpaqueToken opaqueToken = new OpaqueToken();

    public boolean isAuthEnabled() {
        return authEnabled;
    }

    public void setAuthEnabled(boolean authEnabled) {
        this.authEnabled = authEnabled;
    }

    public TokenType getTokenType() {
        return tokenType;
    }

    public void setTokenType(TokenType tokenType) {
        this.tokenType = tokenType == null ? TokenType.JWT : tokenType;
    }

    public List<String> getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? new ArrayList<>() : new ArrayList<>(trustedProxies);
    }

    public Jwt getJwt() {
        return jwt;
    }

    public void setJwt(Jwt jwt) {
        this.jwt = jwt == null ? new Jwt() : jwt;
    }

    public OpaqueToken getOpaqueToken() {
        return opaqueToken;
    }

    public void setOpaqueToken(OpaqueToken opaqueToken) {
        this.opaqueToken = opaqueToken == null ? new OpaqueToken() : opaqueToken;
    }

    /**
     * Gateway token 类型。
     */
    public enum TokenType {
        /**
         * JWT 自包含 token。
         */
        JWT,
        /**
         * OAuth2 opaque/reference token。
         */
        OPAQUE
    }

    /**
     * JWT 校验参数：地址与算法来自 {@code spring.security.oauth2.resourceserver.jwt.*}，
     * 时钟偏差与撤销检查来自 {@code chaos.security.token.jwt.*}。
     */
    public static class Jwt {

        /**
         * 是否在网关检查 JWT 撤销黑名单（需接入 {@code JwtRevocationService}，如 {@code chaos-redis-starter}）。
         */
        private boolean revocationCheckEnabled = true;

        /**
         * JWT 撤销黑名单服务（如 Redis）发生超时或不可用异常时是否放行请求。
         *
         * <p>默认 {@code false}（fail-closed，受控返回 503 JSON 响应）：已退出登录或被强制下线的令牌不会因为黑名单存储抖动而重新放行；
         * 对网关可用性优先级高于撤销实时性的场景可显式设为 {@code true}，此时异常记录告警日志与治理指标后放行。</p>
         */
        private boolean revocationFailOpen = false;

        /**
         * JWK Set URI。
         */
        private String jwkSetUri;

        /**
         * 期望的签发方（iss）；配置后签发方不一致的 token 会被拒绝。
         */
        private String issuerUri;

        /**
         * 允许的受众（aud）列表；配置后 token 的 aud 必须至少命中其中一个。
         */
        private List<String> audiences = new ArrayList<>();

        /**
         * 允许的 JWS 签名算法，默认只接受 RS256，防止算法混淆。
         */
        private List<String> jwsAlgorithms = new ArrayList<>(List.of("RS256"));

        /**
         * exp/nbf 校验允许的时钟偏差。
         */
        private Duration clockSkew = Duration.ofSeconds(60);

        public String getIssuerUri() {
            return issuerUri;
        }

        public void setIssuerUri(String issuerUri) {
            this.issuerUri = issuerUri;
        }

        public List<String> getAudiences() {
            return audiences;
        }

        public void setAudiences(List<String> audiences) {
            this.audiences = audiences == null ? new ArrayList<>() : audiences;
        }

        public List<String> getJwsAlgorithms() {
            return jwsAlgorithms;
        }

        public void setJwsAlgorithms(List<String> jwsAlgorithms) {
            this.jwsAlgorithms = jwsAlgorithms == null ? new ArrayList<>() : jwsAlgorithms;
        }

        public Duration getClockSkew() {
            return clockSkew;
        }

        public void setClockSkew(Duration clockSkew) {
            this.clockSkew = clockSkew;
        }

        public boolean isRevocationCheckEnabled() {
            return revocationCheckEnabled;
        }

        public void setRevocationCheckEnabled(boolean revocationCheckEnabled) {
            this.revocationCheckEnabled = revocationCheckEnabled;
        }

        public boolean isRevocationFailOpen() {
            return revocationFailOpen;
        }

        public void setRevocationFailOpen(boolean revocationFailOpen) {
            this.revocationFailOpen = revocationFailOpen;
        }

        public String getJwkSetUri() {
            return jwkSetUri;
        }

        public void setJwkSetUri(String jwkSetUri) {
            this.jwkSetUri = jwkSetUri;
        }
    }

    /**
     * Opaque token 内省参数：端点与凭据来自 {@code spring.security.oauth2.resourceserver.opaquetoken.*}，
     * 缓存与超时来自 {@code chaos.security.token.opaque.*}。
     */
    public static class OpaqueToken {

        /**
         * introspection 端点地址。
         */
        private String introspectionUri;

        /**
         * 调用 introspection 端点使用的 OAuth2 client_id。
         */
        private String clientId;

        /**
         * 调用 introspection 端点使用的 OAuth2 client_secret。
         */
        private String clientSecret;

        /**
         * introspection 成功结果的本地缓存时长；实际 TTL 取该值与 token exp 的较小值，0 表示不缓存。
         *
         * <p>缓存会让已撤销 token 在 TTL 内继续可用，属于性能与撤销实时性的折中。</p>
         */
        private Duration cacheTtl = Duration.ofSeconds(30);

        /**
         * introspection 本地缓存最多保留的 token 数。
         */
        private int cacheMaxSize = 10_000;

        /**
         * 调用 introspection 端点的整体超时时间（{@code chaos.security.token.opaque.read-timeout}），避免授权服务器变慢拖垮网关。
         */
        private Duration timeout = Duration.ofSeconds(3);

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl;
        }

        public int getCacheMaxSize() {
            return cacheMaxSize;
        }

        public void setCacheMaxSize(int cacheMaxSize) {
            this.cacheMaxSize = cacheMaxSize;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }

        public String getIntrospectionUri() {
            return introspectionUri;
        }

        public void setIntrospectionUri(String introspectionUri) {
            this.introspectionUri = introspectionUri;
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }
    }
}
