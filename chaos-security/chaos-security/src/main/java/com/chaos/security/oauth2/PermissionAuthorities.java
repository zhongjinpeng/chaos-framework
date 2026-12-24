package com.chaos.security.oauth2;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * 把 token 中的权限编码转换为 Spring Security authority。
 *
 * <p>权限编码原样作为 authority，与角色（{@code ROLE_} 前缀）、作用域（{@code SCOPE_} 前缀）共用一个命名空间。
 * 权限编码若叫 {@code ROLE_admin} 或 {@code SCOPE_internal.delegate}，就会变成同名 authority，骗过业务里的
 * {@code hasRole('admin')} / {@code hasAuthority('SCOPE_internal.delegate')}。这类权限编码不转换为 authority
 * （{@code LoginUser.permissions()} 里仍然保留，{@code @Permission} 的精确匹配不受影响），并对每个编码告警一次。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
final class PermissionAuthorities {

    private static final Logger LOGGER = LoggerFactory.getLogger(PermissionAuthorities.class);

    private static final int MAX_REPORTED = 256;

    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    private PermissionAuthorities() {
    }

    /**
     * 转换权限编码，丢弃占用角色或作用域前缀的编码。
     *
     * @param permissions token 中的权限编码
     * @return 可以安全加入认证对象的 authority
     */
    static Set<SimpleGrantedAuthority> toAuthorities(Set<String> permissions) {
        Set<SimpleGrantedAuthority> authorities = new LinkedHashSet<>();
        for (String permission : permissions) {
            if (permission == null || permission.isBlank()) {
                continue;
            }
            if (usesReservedPrefix(permission)) {
                if (REPORTED.size() < MAX_REPORTED && REPORTED.add(permission)) {
                    LOGGER.warn("权限编码 {} 以 ROLE_ / SCOPE_ 开头，会与角色或作用域 authority 混淆，已忽略、不作为 authority；"
                                    + "请修改该权限编码", permission);
                }
                continue;
            }
            authorities.add(new SimpleGrantedAuthority(permission));
        }
        return authorities;
    }

    /**
     * 权限编码是否占用了角色或作用域的 authority 前缀（忽略大小写和首尾空白）。
     *
     * @param permission 权限编码
     * @return 占用时返回 {@code true}
     */
    static boolean usesReservedPrefix(String permission) {
        String normalized = permission.trim().toUpperCase(Locale.ROOT);
        return normalized.startsWith("ROLE_") || normalized.startsWith("SCOPE_");
    }
}
