package com.chaos.security.api.auth;

import java.util.Arrays;
import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Chaos JWT claim 名称。
 *
 * <p>授权服务器和资源服务器共享同一套 claim 常量，避免字符串散落导致 token 解析不一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosJwtClaims {

    /**
     * 用户 ID。
     */
    public static final String USER_ID = "userId";

    /**
     * 用户名。
     */
    public static final String USERNAME = "username";

    /**
     * 租户 ID。
     */
    public static final String TENANT_ID = "tenantId";

    /**
     * 角色编码集合。
     */
    public static final String ROLES = "roles";

    /**
     * 权限编码集合。
     */
    public static final String PERMISSIONS = "permissions";

    /**
     * OAuth2 客户端 ID。
     */
    public static final String CLIENT_ID = "clientId";

    /**
     * OAuth2 grant_type。
     */
    public static final String GRANT_TYPE = "grantType";

    /**
     * 登录设备 ID。
     */
    public static final String DEVICE_ID = "deviceId";

    /**
     * 用户权限版本号（用于权限变更后实时校验旧令牌是否过期）。
     */
    public static final String PERMISSION_VERSION = "permVer";

    /**
     * OAuth2 标准权限范围 claim。
     */
    public static final String SCOPE = "scope";

    /**
     * 部分授权服务器使用的权限范围缩写 claim。
     */
    public static final String SCP = "scp";

    /**
     * OpenID Connect 常用用户名 claim。
     */
    public static final String PREFERRED_USERNAME = "preferred_username";

    private ChaosJwtClaims() {
    }

    /**
     * 把 OAuth2 scope / scp claim 解析为不可变集合（兼容集合与空格或逗号分隔字符串）。
     *
     * @param claim claim 原始值，可为 {@code null}
     * @return scope 集合
     */
    public static Set<String> asScopeSet(Object claim) {
        if (claim instanceof Collection<?> values) {
            return values.stream()
                    .filter(Objects::nonNull)
                    .map(Object::toString)
                    .flatMap(raw -> Arrays.stream(raw.split("[\\s,]+")))
                    .map(String::trim)
                    .filter(value -> !value.isBlank())
                    .collect(Collectors.toUnmodifiableSet());
        }
        if (claim instanceof String value && !value.isBlank()) {
            return Arrays.stream(value.split("[\\s,]+"))
                    .map(String::trim)
                    .filter(item -> !item.isBlank())
                    .collect(Collectors.toUnmodifiableSet());
        }
        return Set.of();
    }

    /**
     * 把角色 / 权限 claim 统一转换为不可变集合。
     *
     * <p>授权中心写入的 roles、permissions 可能是集合，也可能是逗号分隔的字符串；
     * 资源服务器与网关必须用同一套解析规则，否则同一个 token 在两边的权限集合会不一致。</p>
     *
     * @param claim claim 原始值，可为 null
     */
    public static Set<String> asStringSet(Object claim) {
        if (claim instanceof Collection<?> values) {
            return values.stream()
                    .filter(Objects::nonNull)
                    .map(Object::toString)
                    .map(String::trim)
                    .filter(value -> !value.isBlank())
                    .collect(Collectors.toUnmodifiableSet());
        }
        if (claim instanceof String value && !value.isBlank()) {
            return Arrays.stream(value.split(","))
                    .map(String::trim)
                    .filter(item -> !item.isBlank())
                    .collect(Collectors.toUnmodifiableSet());
        }
        return Set.of();
    }
}
