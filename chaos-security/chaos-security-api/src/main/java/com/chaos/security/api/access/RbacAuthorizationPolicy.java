package com.chaos.security.api.access;

import java.util.Objects;
import java.util.Set;

/**
 * 基于角色和权限编码的 RBAC 策略。
 *
 * <p>仅在命中管理员角色（默认 {@link #DEFAULT_SUPER_ADMIN_ROLE}，可限定平台租户）或权限编码时返回 ALLOW；未命中时返回 ABSTAIN，
 * 由 {@link DefaultAuthorizationManager} 在全部策略都未放行时统一拒绝。</p>
 *
 * <p>可选能力：{@link RoleHierarchy} 展开继承角色；权限编码通配匹配见 {@link PermissionPatterns}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RbacAuthorizationPolicy implements AuthorizationPolicy {

    /**
     * 默认超级管理员角色编码。
     *
     * <p>4.4.0 之前默认是 {@code admin}：token 的 roles 里只要有 {@code admin} 就跳过全部权限判断，而这个名字太容易和
     * 业务自建角色撞名（租户管理员建一个编码为 admin 的角色即可越权）。新编码带冒号，常见的角色编码规则
     * （字母、数字、下划线、连字符）建不出同名角色。仍要使用 {@code admin} 时显式配置
     * {@code chaos.security.access.admin-roles} / {@code chaos.gateway.access.admin-roles}。</p>
     *
     * @since 4.4.0
     */
    public static final String DEFAULT_SUPER_ADMIN_ROLE = "platform:super-admin";

    private final String id;

    private final Set<String> adminRoles;

    private final RoleHierarchy roleHierarchy;

    private final boolean wildcardPermissionEnabled;

    private final Set<String> adminTenantIds;

    /**
     * 创建默认 RBAC 策略。
     */
    public RbacAuthorizationPolicy() {
        this("rbac", Set.of(DEFAULT_SUPER_ADMIN_ROLE));
    }

    /**
     * 创建 RBAC 策略。
     */
    public RbacAuthorizationPolicy(String id, Set<String> adminRoles) {
        this(id, adminRoles, RoleHierarchy.none(), false);
    }

    /**
     * 创建支持角色继承与权限通配的 RBAC 策略。
     *
     * @param id 策略 ID
     * @param adminRoles 命中即放行的管理员角色
     * @param roleHierarchy 角色继承关系，为 null 时不做展开
     * @param wildcardPermissionEnabled 是否允许主体权限编码使用 {@code *} 通配
     */
    public RbacAuthorizationPolicy(
            String id,
            Set<String> adminRoles,
            RoleHierarchy roleHierarchy,
            boolean wildcardPermissionEnabled) {
        this(id, adminRoles, roleHierarchy, wildcardPermissionEnabled, Set.of());
    }

    /**
     * 创建带平台租户条件的 RBAC 策略。
     *
     * @param id 策略 ID
     * @param adminRoles 命中即放行的管理员角色
     * @param roleHierarchy 角色继承关系，为 null 时不做展开
     * @param wildcardPermissionEnabled 是否允许主体权限编码使用 {@code *} 通配
     * @param adminTenantIds 管理员角色放行只对这些租户的主体生效（通常是平台租户）；为空时不限制租户。
     *                       多租户部署应当配置：否则任何租户里拿到管理员角色编码的主体都会跳过全部权限判断
     * @since 4.4.0
     */
    public RbacAuthorizationPolicy(
            String id,
            Set<String> adminRoles,
            RoleHierarchy roleHierarchy,
            boolean wildcardPermissionEnabled,
            Set<String> adminTenantIds) {
        this.id = Objects.requireNonNullElse(id, "rbac");
        this.adminRoles = AccessCollections.copyStrings(adminRoles);
        this.roleHierarchy = roleHierarchy == null ? RoleHierarchy.none() : roleHierarchy;
        this.wildcardPermissionEnabled = wildcardPermissionEnabled;
        this.adminTenantIds = AccessCollections.copyStrings(adminTenantIds);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public AuthorizationDecision decide(AuthorizationRequest request) {
        if (request == null || request.action().isBlank()) {
            return AuthorizationDecision.abstain("missing action");
        }
        AccessSubject subject = request.subject();
        if (subject.anonymous()) {
            return AuthorizationDecision.abstain("anonymous subject");
        }
        Set<String> roles = roleHierarchy.reachableRoles(subject.roles());
        if (roles.stream().anyMatch(adminRoles::contains)
                && (adminTenantIds.isEmpty() || adminTenantIds.contains(subject.tenantId()))) {
            return AuthorizationDecision.allow(id, "matched admin role");
        }
        if (subject.permissions().contains(request.action())) {
            return AuthorizationDecision.allow(id, "matched permission");
        }
        if (wildcardPermissionEnabled && PermissionPatterns.matchesAny(subject.permissions(), request.action())) {
            return AuthorizationDecision.allow(id, "matched wildcard permission");
        }
        return AuthorizationDecision.abstain("missing permission");
    }
}
