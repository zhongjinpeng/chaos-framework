package com.chaos.gateway.security;

import com.chaos.gateway.config.GatewaySharedSettings;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;

/**
 * Gateway JWT 解码器工厂。
 *
 * <p>{@code NimbusReactiveJwtDecoder.withJwkSetUri(...).build()} 默认只校验 exp/nbf，
 * 不校验签发方和受众：同一个 JWKS 为其他客户端、其他受众签发的 token 也能通过网关。
 * 这里统一补齐 iss、aud 与签名算法白名单校验。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class GatewayJwtDecoders {

    private GatewayJwtDecoders() {
    }

    /**
     * 按网关配置创建带完整校验链的响应式 JWT 解码器。
     */
    public static NimbusReactiveJwtDecoder create(GatewaySharedSettings.Jwt jwt) {
        List<SignatureAlgorithm> algorithms = signatureAlgorithms(jwt.getJwsAlgorithms());
        NimbusReactiveJwtDecoder.JwkSetUriReactiveJwtDecoderBuilder builder =
                NimbusReactiveJwtDecoder.withJwkSetUri(jwt.getJwkSetUri())
                        // 未知 kid 会触发重新拉取 JWK Set：加上最短间隔、并发合并与超时，防止伪造令牌把服务变成授权服务器的放大器。
                        .webClient(JwkSetFetchThrottle.webClient());
        algorithms.forEach(builder::jwsAlgorithm);
        NimbusReactiveJwtDecoder decoder = builder.build();
        decoder.setJwtValidator(validator(jwt));
        return decoder;
    }

    /**
     * 解析签名算法白名单；未知算法（包括 {@code none}）直接启动失败。
     */
    static List<SignatureAlgorithm> signatureAlgorithms(List<String> configured) {
        List<String> names = configured == null || configured.isEmpty() ? List.of("RS256") : configured;
        List<SignatureAlgorithm> algorithms = new ArrayList<>();
        for (String name : names) {
            SignatureAlgorithm algorithm = name == null ? null : SignatureAlgorithm.from(name.trim());
            if (algorithm == null) {
                throw new IllegalStateException("Unsupported spring.security.oauth2.resourceserver.jwt.jws-algorithms value: " + name);
            }
            algorithms.add(algorithm);
        }
        return algorithms;
    }

    /**
     * 构建 JWT claim 校验器：时间窗口与 {@code exp} 必选，签发方和受众在配置后强制校验。
     *
     * <p>{@link JwtTimestampValidator} 只在 token 带 {@code exp} 时才检查过期，不带 {@code exp} 的 token 会被永久接受，
     * 因此额外要求 {@code exp} 必须存在。</p>
     */
    public static OAuth2TokenValidator<Jwt> validator(GatewaySharedSettings.Jwt jwt) {
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        Duration clockSkew = jwt.getClockSkew() == null ? Duration.ofSeconds(60) : jwt.getClockSkew();
        validators.add(new JwtTimestampValidator(clockSkew));
        validators.add(token -> token.getExpiresAt() != null
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_TOKEN, "The exp claim is required", null)));
        if (jwt.getIssuerUri() != null && !jwt.getIssuerUri().isBlank()) {
            validators.add(new JwtIssuerValidator(jwt.getIssuerUri().trim()));
        }
        List<String> audiences = jwt.getAudiences().stream()
                .filter(audience -> audience != null && !audience.isBlank())
                .map(String::trim)
                .toList();
        if (!audiences.isEmpty()) {
            validators.add(new JwtClaimValidator<Collection<String>>(
                    JwtClaimNames.AUD,
                    tokenAudiences -> tokenAudiences != null && tokenAudiences.stream().anyMatch(audiences::contains)
            ));
        }
        return new DelegatingOAuth2TokenValidator<>(validators);
    }
}
