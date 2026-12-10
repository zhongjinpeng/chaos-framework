package com.chaos.autoconfigure.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 访问令牌校验的 Chaos 扩展配置（{@code chaos.security.token.*}），Servlet 资源服务、WebFlux 资源服务与网关共用。
 *
 * <p>JWK Set、签发方、受众、签名算法与 introspection 端点/凭据统一使用 Spring Boot 标准的
 * {@code spring.security.oauth2.resourceserver.jwt.*} / {@code spring.security.oauth2.resourceserver.opaquetoken.*}；
 * 这里只放标准键没有覆盖的能力：令牌模式、撤销黑名单检查、时钟偏差、introspection 缓存与超时。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.security.token")
public class ChaosResourceServerProperties {

    /**
     * 访问令牌校验模式：{@code jwt}（自包含本地验签）或 {@code opaque}（集中式远程内省）。
     */
    @NotNull(message = "chaos.security.token.type must not be null")
    private TokenType type = TokenType.JWT;

    /**
     * JWT 校验扩展配置。
     */
    @Valid
    @NotNull(message = "chaos.security.token.jwt must not be null")
    private Jwt jwt = new Jwt();

    /**
     * Opaque token introspection 扩展配置。
     */
    @Valid
    @NotNull(message = "chaos.security.token.opaque must not be null")
    private Opaque opaque = new Opaque();

    public TokenType getType() {
        return type;
    }

    public void setType(TokenType type) {
        this.type = type == null ? TokenType.JWT : type;
    }

    public Jwt getJwt() {
        return jwt;
    }

    public void setJwt(Jwt jwt) {
        this.jwt = jwt == null ? new Jwt() : jwt;
    }

    public Opaque getOpaque() {
        return opaque;
    }

    public void setOpaque(Opaque opaque) {
        this.opaque = opaque == null ? new Opaque() : opaque;
    }

    /**
     * JWT 校验扩展配置。
     */
    public static class Jwt {

        /**
         * 是否检查 JWT 撤销黑名单（需接入 {@code JwtRevocationService}，如 {@code chaos-redis-starter}）；
         * opaque token 同样按该开关检查黑名单。
         */
        private boolean revocationCheckEnabled = true;

        /**
         * 撤销服务（如 Redis）超时或异常时是否放行。
         *
         * <p>默认 {@code false}（fail-closed，返回 503）：已注销或被踢下线的 token 不会因为黑名单存储故障而重新生效。
         * 对可用性要求高于撤销实时性的系统可以显式改为 {@code true}，此时异常只记录告警日志与治理指标。</p>
         */
        private boolean revocationFailOpen = false;

        /**
         * exp/nbf 校验允许的时钟偏差，作用于网关与 WebFlux 资源服务自建的 JWT 解码器；
         * Servlet 资源服务使用 Spring Boot 创建的解码器（Spring Security 默认 60 秒）。
         */
        @NotNull(message = "chaos.security.token.jwt.clock-skew must not be null")
        private Duration clockSkew = Duration.ofSeconds(60);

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

        public Duration getClockSkew() {
            return clockSkew;
        }

        public void setClockSkew(Duration clockSkew) {
            this.clockSkew = clockSkew;
        }
    }

    /**
     * Opaque token introspection 扩展配置。
     */
    public static class Opaque {

        /**
         * Introspection 成功结果的本地缓存有效期，默认 30 秒；实际 TTL 取该值与 token exp 的较小值，设为 0 关闭缓存。
         *
         * <p>缓存会让已撤销 token 在 TTL 内继续可用，开启撤销黑名单检查可以弥补。</p>
         */
        @NotNull(message = "chaos.security.token.opaque.cache-ttl must not be null")
        private Duration cacheTtl = Duration.ofSeconds(30);

        /**
         * Introspection 本地缓存最大条目数，默认 10000。
         */
        @Min(value = 1, message = "chaos.security.token.opaque.cache-max-size must be positive")
        private int cacheMaxSize = 10_000;

        /**
         * Introspection HTTP 连接超时时间，默认 1 秒（Servlet 资源服务）。
         */
        @NotNull(message = "chaos.security.token.opaque.connect-timeout must not be null")
        private Duration connectTimeout = Duration.ofSeconds(1);

        /**
         * Introspection 调用超时时间，默认 3 秒；Servlet 作为读取超时，WebFlux 与网关作为整体调用超时。
         */
        @NotNull(message = "chaos.security.token.opaque.read-timeout must not be null")
        private Duration readTimeout = Duration.ofSeconds(3);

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

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }
    }

    /**
     * 访问令牌类型。
     */
    public enum TokenType {
        /**
         * JWT 自包含 token，本地验签。
         */
        JWT,
        /**
         * OAuth2 opaque/reference token，调用授权服务器 introspection 校验。
         */
        OPAQUE
    }
}
