package com.chaos.authorization.mfa;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 两步验证配置。启用后，绑定了第二验证因子的用户在第一步通过后得到 {@code mfa_token}，提交验证码后才签发令牌。
 *
 * @author Michael
 * @since 4.4.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.authorization.mfa")
public class MfaProperties {

    /**
     * 是否启用。需要业务提供 {@code TotpSecretSource} 或其它 {@code SecondFactor} Bean。
     */
    private boolean enabled;

    /**
     * 哪些登录方式需要第二步验证。自定义的 {@code SecondFactorPolicy} Bean 会取代该配置。
     */
    private List<String> grantTypes = new ArrayList<>(List.of("password", "sms_code", "email_code", "external"));

    /**
     * 第一步通过后提交验证码的有效期。
     */
    @NotNull
    private Duration ttl = Duration.ofMinutes(5);

    /**
     * 一次登录最多尝试的次数。
     */
    @Positive
    private int maxAttempts = 5;

    /**
     * Redis key 前缀。
     */
    @NotBlank
    private String redisKeyPrefix = "chaos:authorization:mfa";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getGrantTypes() {
        return grantTypes;
    }

    public void setGrantTypes(List<String> grantTypes) {
        this.grantTypes = grantTypes == null ? new ArrayList<>() : grantTypes;
    }

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public String getRedisKeyPrefix() {
        return redisKeyPrefix;
    }

    public void setRedisKeyPrefix(String redisKeyPrefix) {
        this.redisKeyPrefix = redisKeyPrefix;
    }
}
