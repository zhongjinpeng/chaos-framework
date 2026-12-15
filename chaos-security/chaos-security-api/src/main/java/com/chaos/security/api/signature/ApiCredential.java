package com.chaos.security.api.signature;

import com.chaos.core.annotation.Beta;
import java.util.Objects;
import java.util.Set;

/**
 * 开放 API 调用方凭据。
 *
 * <p>签名通过后，调用方以 {@code LoginUser(userId = "app:" + appKey, tenantId, permissions)} 的身份进入业务代码，
 * 因此 {@code @RequireAccess}、租户隔离等规则对开放 API 同样生效。</p>
 *
 * @param appKey 调用方标识
 * @param secret 签名密钥，只在服务端保存，不随请求传输
 * @param tenantId 调用方所属租户；不区分租户时为 {@code null}
 * @param permissions 调用方拥有的权限编码
 * @param enabled 是否启用；停用后签名校验直接失败
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ApiCredential(
        String appKey,
        String secret,
        String tenantId,
        Set<String> permissions,
        boolean enabled
) {

    /**
     * 校验必填字段。
     */
    public ApiCredential {
        if (appKey == null || appKey.isBlank()) {
            throw new IllegalArgumentException("appKey must not be blank");
        }
        Objects.requireNonNull(secret, "secret must not be null");
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
    }

    /**
     * 不在日志与异常中输出密钥。
     */
    @Override
    public String toString() {
        return "ApiCredential[appKey=" + appKey + ", tenantId=" + tenantId + ", permissions=" + permissions
                + ", enabled=" + enabled + "]";
    }
}
