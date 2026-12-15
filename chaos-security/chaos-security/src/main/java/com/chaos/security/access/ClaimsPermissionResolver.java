package com.chaos.security.access;

import com.chaos.security.api.auth.LoginUser;
import java.util.Set;

/**
 * 默认权限解析器：直接使用令牌声明里的权限集合。
 *
 * @author Michael
 * @since 1.0.0
 */
public class ClaimsPermissionResolver implements PermissionResolver {

    @Override
    public Set<String> resolve(LoginUser user) {
        return user == null ? Set.of() : user.permissions();
    }
}
