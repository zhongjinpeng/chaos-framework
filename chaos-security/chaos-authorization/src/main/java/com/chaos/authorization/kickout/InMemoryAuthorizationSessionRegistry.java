package com.chaos.authorization.kickout;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 基于本地内存的授权会话索引（同时支持多租户隔离维度与单租户兼容查询）。
 *
 * <p>该实现适合单实例开发和测试环境。生产多实例部署应优先使用 Redis 索引，
 * 避免不同授权服务器实例之间会话状态不一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemoryAuthorizationSessionRegistry implements AuthorizationSessionRegistry {

    private static final String KEY_SEPARATOR = "\u001F";

    private static final int DEFAULT_MAX_SESSIONS = 10_000;

    private final int maxSessions;

    private final ConcurrentMap<String, AuthorizationSession> sessions = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<String>> globalIndex = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<String>> clientIndex = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<String>> deviceIndex = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<String>> tenantIndex = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<String>> tenantPrincipalIndex = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<String>> tenantClientIndex = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<String>> tenantDeviceIndex = new ConcurrentHashMap<>();

    /**
     * 创建默认容量的本地会话索引。
     */
    public InMemoryAuthorizationSessionRegistry() {
        this(DEFAULT_MAX_SESSIONS);
    }

    /**
     * 创建指定容量的本地会话索引。
     *
     * @param maxSessions 最大会话容量
     */
    public InMemoryAuthorizationSessionRegistry(int maxSessions) {
        this.maxSessions = Math.max(1, maxSessions);
    }

    @Override
    public boolean isTenantIndexed() {
        return true;
    }

    /**
     * 保存租户维度、用户全局索引、客户端索引及设备索引。
     */
    @Override
    public void save(OAuth2Authorization authorization) {
        if (authorization == null) {
            return;
        }
        AuthorizationSession session = AuthorizationSession.from(authorization);
        if (!sessions.containsKey(session.authorizationId()) && sessions.size() >= maxSessions) {
            throw new IllegalStateException(
                    "Local authorization session registry capacity exceeded, configure Redis registry or increase max-local-sessions"
            );
        }
        AuthorizationSession previous = sessions.put(session.authorizationId(), session);
        removePreviousIndexes(previous);

        globalIndex.computeIfAbsent(session.principalName(), key -> ConcurrentHashMap.newKeySet())
                .add(session.authorizationId());
        clientIndex.computeIfAbsent(clientKey(session.principalName(), session.registeredClientId()),
                        key -> ConcurrentHashMap.newKeySet())
                .add(session.authorizationId());
        if (session.deviceId() != null && !session.deviceId().isBlank()) {
            deviceIndex.computeIfAbsent(
                            deviceKey(session.principalName(), session.registeredClientId(), session.deviceId()),
                            key -> ConcurrentHashMap.newKeySet())
                    .add(session.authorizationId());
        }

        String tenantId = session.tenantId();
        if (!tenantId.isEmpty()) {
            tenantIndex.computeIfAbsent(tenantId, key -> ConcurrentHashMap.newKeySet())
                    .add(session.authorizationId());
            tenantPrincipalIndex.computeIfAbsent(tenantPrincipalKey(tenantId, session.principalName()),
                            key -> ConcurrentHashMap.newKeySet())
                    .add(session.authorizationId());
            tenantClientIndex.computeIfAbsent(
                            tenantClientKey(tenantId, session.principalName(), session.registeredClientId()),
                            key -> ConcurrentHashMap.newKeySet())
                    .add(session.authorizationId());
            if (session.deviceId() != null && !session.deviceId().isBlank()) {
                tenantDeviceIndex.computeIfAbsent(
                                tenantDeviceKey(tenantId, session.principalName(), session.registeredClientId(), session.deviceId()),
                                key -> ConcurrentHashMap.newKeySet())
                        .add(session.authorizationId());
            }
        }
    }

    @Override
    public Set<AuthorizationSession> findByTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return Set.of();
        }
        return snapshot(tenantIndex.get(tenantId.trim()));
    }

    @Override
    public Set<AuthorizationSession> findByTenantAndPrincipal(String tenantId, String principalName) {
        if (principalName == null || principalName.isBlank()) {
            return Set.of();
        }
        if (tenantId == null || tenantId.isBlank()) {
            return findByPrincipal(principalName);
        }
        return snapshot(tenantPrincipalIndex.get(tenantPrincipalKey(tenantId.trim(), principalName)));
    }

    @Override
    public Set<AuthorizationSession> findByTenantPrincipalAndClient(
            String tenantId,
            String principalName,
            String registeredClientId) {
        if (tenantId == null || tenantId.isBlank()) {
            return findByPrincipalAndClient(principalName, registeredClientId);
        }
        return snapshot(tenantClientIndex.get(tenantClientKey(tenantId.trim(), principalName, registeredClientId)));
    }

    @Override
    public Set<AuthorizationSession> findByTenantPrincipalClientAndDevice(
            String tenantId,
            String principalName,
            String registeredClientId,
            String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Set.of();
        }
        if (tenantId == null || tenantId.isBlank()) {
            return findByPrincipalClientAndDevice(principalName, registeredClientId, deviceId);
        }
        return snapshot(tenantDeviceIndex.get(
                tenantDeviceKey(tenantId.trim(), principalName, registeredClientId, deviceId)));
    }

    /**
     * 查询用户在指定客户端下的授权会话快照。
     */
    @Override
    public Set<AuthorizationSession> findByPrincipalAndClient(String principalName, String registeredClientId) {
        return snapshot(clientIndex.get(clientKey(principalName, registeredClientId)));
    }

    /**
     * 查询用户在指定客户端和设备下的授权会话快照。
     */
    @Override
    public Set<AuthorizationSession> findByPrincipalClientAndDevice(
            String principalName,
            String registeredClientId,
            String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Set.of();
        }
        return snapshot(deviceIndex.get(deviceKey(principalName, registeredClientId, deviceId)));
    }

    /**
     * 查询用户全部授权会话快照。
     */
    @Override
    public Set<AuthorizationSession> findByPrincipal(String principalName) {
        return snapshot(globalIndex.get(principalName));
    }

    /**
     * 删除授权对象对应的索引。
     */
    @Override
    public void remove(OAuth2Authorization authorization) {
        if (authorization == null) {
            return;
        }
        remove(
                AuthorizationSession.resolveTenantId(authorization),
                authorization.getPrincipalName(),
                authorization.getRegisteredClientId(),
                authorization.getId()
        );
    }

    @Override
    public void remove(String tenantId, String principalName, String registeredClientId, String authorizationId) {
        if (authorizationId == null || authorizationId.isBlank()) {
            return;
        }
        AuthorizationSession session = sessions.remove(authorizationId);
        String effectiveTenant = (tenantId != null && !tenantId.isBlank())
                ? tenantId.trim()
                : (session == null ? "" : session.tenantId());
        String effectivePrincipal = (principalName != null && !principalName.isBlank())
                ? principalName
                : (session == null ? "" : session.principalName());
        String effectiveClient = (registeredClientId != null && !registeredClientId.isBlank())
                ? registeredClientId
                : (session == null ? "" : session.registeredClientId());
        String effectiveDevice = session == null || session.deviceId() == null ? "" : session.deviceId();

        removeFrom(globalIndex, effectivePrincipal, authorizationId);
        if (!effectiveClient.isBlank()) {
            removeFrom(clientIndex, clientKey(effectivePrincipal, effectiveClient), authorizationId);
        }
        if (!effectiveDevice.isBlank()) {
            removeFrom(deviceIndex, deviceKey(effectivePrincipal, effectiveClient, effectiveDevice), authorizationId);
        }
        if (!effectiveTenant.isEmpty()) {
            removeFrom(tenantIndex, effectiveTenant, authorizationId);
            if (!effectivePrincipal.isBlank()) {
                removeFrom(tenantPrincipalIndex, tenantPrincipalKey(effectiveTenant, effectivePrincipal), authorizationId);
            }
            if (!effectivePrincipal.isBlank() && !effectiveClient.isBlank()) {
                removeFrom(tenantClientIndex,
                        tenantClientKey(effectiveTenant, effectivePrincipal, effectiveClient), authorizationId);
            }
            if (!effectivePrincipal.isBlank() && !effectiveClient.isBlank() && !effectiveDevice.isBlank()) {
                removeFrom(tenantDeviceIndex,
                        tenantDeviceKey(effectiveTenant, effectivePrincipal, effectiveClient, effectiveDevice),
                        authorizationId);
            }
        }
    }

    /**
     * 删除指定授权 ID 的索引。
     */
    @Override
    public void remove(String principalName, String registeredClientId, String authorizationId) {
        remove("", principalName, registeredClientId, authorizationId);
    }

    private void removeFrom(ConcurrentMap<String, Set<String>> index, String key, String authorizationId) {
        if (key == null || key.isBlank() || authorizationId == null || authorizationId.isBlank()) {
            return;
        }
        Set<String> authorizationIds = index.get(key);
        if (authorizationIds == null) {
            return;
        }
        authorizationIds.remove(authorizationId);
        if (authorizationIds.isEmpty()) {
            index.remove(key, authorizationIds);
        }
    }

    private void removePreviousIndexes(AuthorizationSession session) {
        if (session == null) {
            return;
        }
        removeFrom(globalIndex, session.principalName(), session.authorizationId());
        removeFrom(clientIndex, clientKey(session.principalName(), session.registeredClientId()), session.authorizationId());
        if (session.deviceId() != null && !session.deviceId().isBlank()) {
            removeFrom(deviceIndex, deviceKey(session.principalName(), session.registeredClientId(), session.deviceId()),
                    session.authorizationId());
        }
        if (!session.tenantId().isEmpty()) {
            removeFrom(tenantIndex, session.tenantId(), session.authorizationId());
            removeFrom(tenantPrincipalIndex, tenantPrincipalKey(session.tenantId(), session.principalName()),
                    session.authorizationId());
            removeFrom(tenantClientIndex,
                    tenantClientKey(session.tenantId(), session.principalName(), session.registeredClientId()),
                    session.authorizationId());
            if (session.deviceId() != null && !session.deviceId().isBlank()) {
                removeFrom(tenantDeviceIndex,
                        tenantDeviceKey(session.tenantId(), session.principalName(), session.registeredClientId(),
                                session.deviceId()),
                        session.authorizationId());
            }
        }
    }

    private Set<AuthorizationSession> snapshot(Set<String> authorizationIds) {
        if (authorizationIds == null || authorizationIds.isEmpty()) {
            return Set.of();
        }
        Set<AuthorizationSession> result = new LinkedHashSet<>();
        authorizationIds.stream()
                .map(sessions::get)
                .filter(Objects::nonNull)
                .forEach(result::add);
        return Set.copyOf(result);
    }

    private String clientKey(String principalName, String registeredClientId) {
        return principalName + KEY_SEPARATOR + registeredClientId;
    }

    private String deviceKey(String principalName, String registeredClientId, String deviceId) {
        return principalName + KEY_SEPARATOR + registeredClientId + KEY_SEPARATOR + deviceId;
    }

    private String tenantPrincipalKey(String tenantId, String principalName) {
        return tenantId + KEY_SEPARATOR + principalName;
    }

    private String tenantClientKey(String tenantId, String principalName, String registeredClientId) {
        return tenantId + KEY_SEPARATOR + principalName + KEY_SEPARATOR + registeredClientId;
    }

    private String tenantDeviceKey(String tenantId, String principalName, String registeredClientId, String deviceId) {
        return tenantId + KEY_SEPARATOR + principalName + KEY_SEPARATOR + registeredClientId + KEY_SEPARATOR + deviceId;
    }
}
