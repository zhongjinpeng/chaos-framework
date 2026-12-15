package com.chaos.web.reactive.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * WebFlux 资源服务器 Bearer 认证参数。
 *
 * <p>不是 {@code @ConfigurationProperties}：由自动装配从统一的令牌配置组装——
 * {@code chaos.security.enabled}、{@code chaos.security.permit-all}、{@code chaos.security.token.*}
 * 以及 Spring Boot 标准的 {@code spring.security.oauth2.resourceserver.*}，Servlet、WebFlux 与网关共用同一组配置键。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
public class ReactiveResourceServerSettings {

    /**
     * 是否启用 Bearer 资源服务器认证（{@code chaos.security.enabled}）。
     */
    private boolean enabled = true;

    /**
     * 令牌校验模式（{@code chaos.security.token.type}）：JWT 自包含令牌验签或 OPAQUE 远程内省。
     */
    private TokenType tokenType = TokenType.JWT;

    /**
     * 允许匿名访问的路径模式（Ant 风格，{@code chaos.security.permit-all}）。
     */
    private List<String> permitAll = new ArrayList<>(List.of("/actuator/health/**"));

    /**
     * JWT 验签与黑名单撤销校验配置。
     */
    private Jwt jwt = new Jwt();

    /**
     * Opaque Token 内省配置。
     */
    private OpaqueToken opaqueToken = new OpaqueToken();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public TokenType getTokenType() {
        return tokenType;
    }

    public void setTokenType(TokenType tokenType) {
        this.tokenType = tokenType == null ? TokenType.JWT : tokenType;
    }

    public List<String> getPermitAll() {
        return permitAll;
    }

    public void setPermitAll(List<String> permitAll) {
        this.permitAll = permitAll == null ? new ArrayList<>() : permitAll;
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
     * 响应式资源服务器令牌模式。
     */
    public enum TokenType {
        /**
         * JWT 自包含令牌。
         */
        JWT,
        /**
         * OAuth2 Opaque / Reference 令牌。
         */
        OPAQUE
    }

    /**
     * 响应式 JWT 验签与撤销检查配置。
     */
    public static class Jwt {

        /**
         * 授权服务器 JWKS 公钥端点地址。
         */
        private String jwkSetUri;

        /**
         * 期望的签发方标识（{@code iss} claim），非空时强制校验。
         */
        private String issuerUri;

        /**
         * 期望的受众列表（{@code aud} claim），非空时要求至少命中一个。
         */
        private List<String> audiences = new ArrayList<>();

        /**
         * 允许的 JWS 签名算法白名单。
         */
        private List<String> jwsAlgorithms = new ArrayList<>(List.of("RS256"));

        /**
         * 令牌时间戳校验允许的时钟偏移。
         */
        private Duration clockSkew = Duration.ofSeconds(60);

        /**
         * 是否开启 JWT 黑名单撤销检查。
         */
        private boolean revocationCheckEnabled = true;

        /**
         * 撤销存储故障时是否降级放行（默认 {@code false} fail-closed 返回 503）。
         */
        private boolean revocationFailOpen = false;

        public String getJwkSetUri() {
            return jwkSetUri;
        }

        public void setJwkSetUri(String jwkSetUri) {
            this.jwkSetUri = jwkSetUri;
        }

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
            this.jwsAlgorithms = jwsAlgorithms == null ? new ArrayList<>(List.of("RS256")) : jwsAlgorithms;
        }

        public Duration getClockSkew() {
            return clockSkew;
        }

        public void setClockSkew(Duration clockSkew) {
            this.clockSkew = clockSkew == null ? Duration.ofSeconds(60) : clockSkew;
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
    }

    /**
     * 响应式 Opaque Token 内省配置。
     */
    public static class OpaqueToken {

        /**
         * 授权服务器 introspection 端点地址。
         */
        private String introspectionUri;

        /**
         * OAuth2 客户端 ID。
         */
        private String clientId;

        /**
         * OAuth2 客户端密钥。
         */
        private String clientSecret;

        /**
         * 内省成功结果的本地缓存时长。
         */
        private Duration cacheTtl = Duration.ofSeconds(30);

        /**
         * 内省本地缓存最大条目数。
         */
        private int cacheMaxSize = 10_000;

        /**
         * 单次远程内省超时时间。
         */
        private Duration timeout = Duration.ofSeconds(3);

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

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl == null ? Duration.ofSeconds(30) : cacheTtl;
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
            this.timeout = timeout == null ? Duration.ofSeconds(3) : timeout;
        }
    }
}
