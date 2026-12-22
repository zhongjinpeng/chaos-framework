package com.chaos.authorization.external;

import java.util.Objects;

/**
 * 外部身份源确认的身份。
 *
 * @param provider    身份源名称
 * @param subject     在该身份源内稳定且唯一的标识，账号绑定应使用它；不要用手机号、邮箱或用户名代替
 * @param username    登录名，可以为空
 * @param displayName 显示名称，可以为空
 * @param mobile      手机号，可以为空
 * @param email       邮箱，可以为空
 *
 * @author Michael
 * @since 4.4.0
 */
public record ExternalIdentity(String provider, String subject, String username, String displayName, String mobile,
                               String email) {

    public ExternalIdentity {
        Objects.requireNonNull(provider, "provider");
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("external identity subject must not be blank");
        }
    }

    @Override
    public String toString() {
        return "ExternalIdentity[provider=" + provider + ", subject=" + subject + "]";
    }
}
