package com.chaos.authorization.kickout;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 授权会话索引。
 *
 * <p>Spring Authorization Server 的通用授权存储只提供按授权 ID 和 token 查询，
 * 这里额外维护租户与用户维度索引，用于登录互踢及按用户/租户强制下线时快速定位活跃授权。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface AuthorizationSessionRegistry {

    /**
     * 当前实现是否为空操作（Noop）占位。
     *
     * @return 非空操作注册表返回 {@code false}
     */
    default boolean isNoop() {
        return false;
    }

    /**
     * 当前实现是否原生维护租户维度索引。
     *
     * @return 原生维护租户索引时返回 {@code true}
     */
    default boolean isTenantIndexed() {
        return false;
    }

    /**
     * 保存授权会话索引。
     *
     * @param authorization 已保存的授权对象
     */
    void save(OAuth2Authorization authorization);

    /**
     * 查询指定租户下的全部活跃授权会话。
     *
     * @param tenantId 租户 ID
     * @return 授权会话集合
     */
    default Set<AuthorizationSession> findByTenant(String tenantId) {
        return Set.of();
    }

    /**
     * 查询指定租户下的活跃授权会话，最多返回 {@code maxResults} 条。
     *
     * @param tenantId 租户 ID
     * @param maxResults 最大返回条数（必须大于 0）
     * @return 授权会话集合
     */
    default Set<AuthorizationSession> findByTenant(String tenantId, int maxResults) {
        if (maxResults <= 0) {
            return Set.of();
        }
        return findByTenant(tenantId).stream()
                .limit(maxResults)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 查询指定租户与用户下的全部授权会话；当 {@code tenantId} 为空时兼容回退至 {@link #findByPrincipal(String)}。
     *
     * @param tenantId 租户 ID，可为空
     * @param principalName 用户主体标识
     * @return 授权会话集合
     */
    default Set<AuthorizationSession> findByTenantAndPrincipal(String tenantId, String principalName) {
        Set<AuthorizationSession> sessions = findByPrincipal(principalName);
        if (tenantId == null || tenantId.isBlank()) {
            return sessions;
        }
        String normalized = tenantId.trim();
        return sessions.stream()
                .filter(session -> session.tenantId().isEmpty() || normalized.equals(session.tenantId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 查询指定租户与用户下的授权会话，最多返回 {@code maxResults} 条。
     *
     * @param tenantId 租户 ID，可为空
     * @param principalName 用户主体标识
     * @param maxResults 最大返回条数（必须大于 0）
     * @return 授权会话集合
     */
    default Set<AuthorizationSession> findByTenantAndPrincipal(String tenantId, String principalName, int maxResults) {
        if (maxResults <= 0) {
            return Set.of();
        }
        return findByTenantAndPrincipal(tenantId, principalName).stream()
                .limit(maxResults)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 查询指定租户、用户在指定 OAuth2 客户端下的授权会话。
     *
     * @param tenantId 租户 ID，可为空
     * @param principalName 用户主体标识
     * @param registeredClientId OAuth2 客户端 ID
     * @return 授权会话集合
     */
    default Set<AuthorizationSession> findByTenantPrincipalAndClient(
            String tenantId,
            String principalName,
            String registeredClientId) {
        Set<AuthorizationSession> sessions = findByPrincipalAndClient(principalName, registeredClientId);
        if (tenantId == null || tenantId.isBlank()) {
            return sessions;
        }
        String normalized = tenantId.trim();
        return sessions.stream()
                .filter(session -> session.tenantId().isEmpty() || normalized.equals(session.tenantId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 查询指定租户、用户、OAuth2 客户端和设备下的授权会话。
     *
     * @param tenantId 租户 ID，可为空
     * @param principalName 用户主体标识
     * @param registeredClientId OAuth2 客户端 ID
     * @param deviceId 设备 ID
     * @return 授权会话集合
     */
    default Set<AuthorizationSession> findByTenantPrincipalClientAndDevice(
            String tenantId,
            String principalName,
            String registeredClientId,
            String deviceId) {
        Set<AuthorizationSession> sessions = findByPrincipalClientAndDevice(principalName, registeredClientId, deviceId);
        if (tenantId == null || tenantId.isBlank()) {
            return sessions;
        }
        String normalized = tenantId.trim();
        return sessions.stream()
                .filter(session -> session.tenantId().isEmpty() || normalized.equals(session.tenantId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 查询指定用户在指定 OAuth2 客户端下的授权会话。
     *
     * @param principalName 用户主体标识
     * @param registeredClientId OAuth2 客户端 ID
     * @return 授权会话集合
     */
    Set<AuthorizationSession> findByPrincipalAndClient(String principalName, String registeredClientId);

    /**
     * 查询指定用户、OAuth2 客户端和设备下的授权会话。
     *
     * @param principalName 用户主体标识
     * @param registeredClientId OAuth2 客户端 ID
     * @param deviceId 设备 ID
     * @return 授权会话集合
     */
    Set<AuthorizationSession> findByPrincipalClientAndDevice(
            String principalName,
            String registeredClientId,
            String deviceId);

    /**
     * 查询指定用户的全部授权会话。
     *
     * @param principalName 用户主体标识
     * @return 授权会话集合
     */
    Set<AuthorizationSession> findByPrincipal(String principalName);

    /**
     * 查询指定用户的授权会话，最多返回 {@code maxResults} 条。
     *
     * @param principalName 用户主体标识
     * @param maxResults 最大返回条数（必须大于 0）
     * @return 授权会话集合
     */
    default Set<AuthorizationSession> findByPrincipal(String principalName, int maxResults) {
        if (maxResults <= 0) {
            return Set.of();
        }
        return findByPrincipal(principalName).stream()
                .limit(maxResults)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 删除授权会话索引。
     *
     * @param authorization 授权对象
     */
    void remove(OAuth2Authorization authorization);

    /**
     * 删除授权会话索引。
     *
     * @param session 授权会话摘要
     */
    default void remove(AuthorizationSession session) {
        if (session == null) {
            return;
        }
        remove(session.tenantId(), session.principalName(), session.registeredClientId(), session.authorizationId());
    }

    /**
     * 删除带租户维度的指定授权 ID 会话索引。
     *
     * @param tenantId 租户 ID，可为空
     * @param principalName 用户主体标识
     * @param registeredClientId OAuth2 客户端 ID，可为空
     * @param authorizationId 授权 ID
     */
    default void remove(String tenantId, String principalName, String registeredClientId, String authorizationId) {
        remove(principalName, registeredClientId, authorizationId);
    }

    /**
     * 删除指定授权 ID 的会话索引。
     *
     * @param principalName 用户主体标识
     * @param registeredClientId OAuth2 客户端 ID，可为空
     * @param authorizationId 授权 ID
     */
    void remove(String principalName, String registeredClientId, String authorizationId);
}
