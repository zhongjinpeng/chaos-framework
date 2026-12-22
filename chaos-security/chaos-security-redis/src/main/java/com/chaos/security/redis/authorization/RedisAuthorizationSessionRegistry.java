package com.chaos.security.redis.authorization;

import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 基于 Redis 的授权会话索引（同时支持多租户隔离维度索引与无租户兼容查询）。
 *
 * <p>JWT token 模式下，授权对象可能存储在 JDBC 或内存中，Redis 索引用于跨实例定位旧授权 ID，
 * 从而实现多授权服务器实例下的登录互踢以及按用户/租户批量强制下线。</p>
 *
 * <p>各维度索引使用 {@link ExpiringRedisIndex}，已过期会话在写入与读取时清除；4.4.0 之前写入的 SET 索引读取时仍会合并。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisAuthorizationSessionRegistry implements AuthorizationSessionRegistry {

    private static final Duration MIN_TTL = Duration.ofMinutes(1);

    private final RedisTemplate<Object, Object> redisTemplate;

    private final String prefix;

    private final Clock clock;

    private final ExpiringRedisIndex index;

    /**
     * 创建 Redis 授权会话索引。
     */
    public RedisAuthorizationSessionRegistry(
            RedisTemplate<Object, Object> redisTemplate,
            ChaosAuthorizationProperties properties) {
        this(redisTemplate, properties, Clock.systemUTC());
    }

    RedisAuthorizationSessionRegistry(
            RedisTemplate<Object, Object> redisTemplate,
            ChaosAuthorizationProperties properties,
            Clock clock) {
        this.redisTemplate = redisTemplate;
        this.prefix = RedisKeyPrefixes.normalize(properties.getKickout().getRedisKeyPrefix(), "chaos:authorization:kickout");
        this.clock = clock;
        this.index = new ExpiringRedisIndex(redisTemplate, prefix, clock);
    }

    @Override
    public boolean isTenantIndexed() {
        return true;
    }

    /**
     * 保存租户维度、用户全局索引和用户加客户端索引。
     */
    @Override
    public void save(OAuth2Authorization authorization) {
        if (authorization == null) {
            return;
        }
        AuthorizationSession session = AuthorizationSession.from(authorization);
        Duration ttl = authorizationTtl(authorization);
        redisTemplate.opsForValue().set(sessionKey(session.authorizationId()), session, ttl);
        for (String indexKey : indexKeys(session.tenantId(), session.principalName(),
                session.registeredClientId(), session.deviceId())) {
            index.add(indexKey, session.authorizationId(), ttl);
        }
    }

    /**
     * 会话所属的全部维度索引键；客户端或设备未知时只包含已知维度。
     */
    private List<String> indexKeys(String tenantId, String principalName, String clientId, String deviceId) {
        boolean hasClient = clientId != null && !clientId.isBlank();
        boolean hasDevice = hasClient && deviceId != null && !deviceId.isBlank();
        List<String> keys = new ArrayList<>();
        keys.add(principalGlobalKey(principalName));
        if (hasClient) {
            keys.add(principalClientKey(principalName, clientId));
        }
        if (hasDevice) {
            keys.add(principalClientDeviceKey(principalName, clientId, deviceId));
        }
        if (!tenantId.isEmpty()) {
            keys.add(tenantKey(tenantId));
            keys.add(tenantPrincipalGlobalKey(tenantId, principalName));
            if (hasClient) {
                keys.add(tenantPrincipalClientKey(tenantId, principalName, clientId));
            }
            if (hasDevice) {
                keys.add(tenantPrincipalClientDeviceKey(tenantId, principalName, clientId, deviceId));
            }
        }
        return keys;
    }

    @Override
    public Set<AuthorizationSession> findByTenant(String tenantId) {
        return findByTenant(tenantId, Integer.MAX_VALUE);
    }

    @Override
    public Set<AuthorizationSession> findByTenant(String tenantId, int maxResults) {
        if (tenantId == null || tenantId.isBlank() || maxResults <= 0) {
            return Set.of();
        }
        return readSessions(tenantKey(tenantId.trim()), maxResults);
    }

    @Override
    public Set<AuthorizationSession> findByTenantAndPrincipal(String tenantId, String principalName) {
        return findByTenantAndPrincipal(tenantId, principalName, Integer.MAX_VALUE);
    }

    @Override
    public Set<AuthorizationSession> findByTenantAndPrincipal(String tenantId, String principalName, int maxResults) {
        if (principalName == null || principalName.isBlank() || maxResults <= 0) {
            return Set.of();
        }
        if (tenantId == null || tenantId.isBlank()) {
            return findByPrincipal(principalName, maxResults);
        }
        return readSessions(tenantPrincipalGlobalKey(tenantId.trim(), principalName), maxResults);
    }

    @Override
    public Set<AuthorizationSession> findByTenantPrincipalAndClient(
            String tenantId,
            String principalName,
            String registeredClientId) {
        if (tenantId == null || tenantId.isBlank()) {
            return findByPrincipalAndClient(principalName, registeredClientId);
        }
        return readSessions(tenantPrincipalClientKey(tenantId.trim(), principalName, registeredClientId));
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
        return readSessions(tenantPrincipalClientDeviceKey(
                tenantId.trim(), principalName, registeredClientId, deviceId));
    }

    /**
     * 查询用户在指定客户端下的授权会话。
     */
    @Override
    public Set<AuthorizationSession> findByPrincipalAndClient(String principalName, String registeredClientId) {
        return readSessions(principalClientKey(principalName, registeredClientId));
    }

    /**
     * 查询用户在指定客户端和设备下的授权会话。
     */
    @Override
    public Set<AuthorizationSession> findByPrincipalClientAndDevice(
            String principalName,
            String registeredClientId,
            String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Set.of();
        }
        return readSessions(principalClientDeviceKey(principalName, registeredClientId, deviceId));
    }

    /**
     * 查询用户全部授权会话。
     */
    @Override
    public Set<AuthorizationSession> findByPrincipal(String principalName) {
        return findByPrincipal(principalName, Integer.MAX_VALUE);
    }

    @Override
    public Set<AuthorizationSession> findByPrincipal(String principalName, int maxResults) {
        if (principalName == null || principalName.isBlank() || maxResults <= 0) {
            return Set.of();
        }
        return readSessions(principalGlobalKey(principalName), maxResults);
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
        if (principalName == null || principalName.isBlank()
                || authorizationId == null || authorizationId.isBlank()) {
            return;
        }
        Object session = StaleValueReader.read(redisTemplate, sessionKey(authorizationId));
        redisTemplate.delete(sessionKey(authorizationId));
        String effectiveTenant = tenantId == null ? "" : tenantId.trim();
        String effectiveClient = registeredClientId;
        String deviceId = "";
        if (session instanceof AuthorizationSession stored) {
            deviceId = stored.deviceId();
            if (effectiveTenant.isEmpty()) {
                effectiveTenant = stored.tenantId();
            }
            if (effectiveClient == null || effectiveClient.isBlank()) {
                effectiveClient = stored.registeredClientId();
            }
        }
        for (String indexKey : indexKeys(effectiveTenant, principalName, effectiveClient, deviceId)) {
            index.remove(indexKey, authorizationId);
        }
    }

    /**
     * 删除指定授权 ID 的索引。
     */
    @Override
    public void remove(String principalName, String registeredClientId, String authorizationId) {
        remove("", principalName, registeredClientId, authorizationId);
    }

    private Set<AuthorizationSession> readSessions(String key) {
        return readSessions(key, Integer.MAX_VALUE);
    }

    private Set<AuthorizationSession> readSessions(String key, int maxResults) {
        if (maxResults <= 0) {
            return Set.of();
        }
        Map<String, AuthorizationSession> result = new LinkedHashMap<>();
        boolean removedStale;
        do {
            // 限量读取时，剔除正文已不存在的成员后要补读，否则会少返回
            removedStale = false;
            for (String authorizationId : index.members(key, maxResults)) {
                if (!collect(authorizationId, maxResults, result)) {
                    index.remove(key, authorizationId);
                    removedStale = true;
                }
            }
        } while (removedStale && maxResults != Integer.MAX_VALUE && result.size() < maxResults);
        if (result.size() < maxResults) {
            for (String authorizationId : index.legacyMembers(key)) {
                if (!collect(authorizationId, maxResults, result)) {
                    index.removeLegacy(key, authorizationId);
                }
            }
        }
        return new LinkedHashSet<>(result.values());
    }

    /**
     * 读取会话正文并加入结果；正文已不存在时返回 {@code false}。
     */
    private boolean collect(String authorizationId, int maxResults, Map<String, AuthorizationSession> result) {
        if (result.containsKey(authorizationId) || result.size() >= maxResults) {
            return true;
        }
        if (StaleValueReader.read(redisTemplate, sessionKey(authorizationId)) instanceof AuthorizationSession session) {
            result.put(authorizationId, session);
            return true;
        }
        return false;
    }

    private Duration authorizationTtl(OAuth2Authorization authorization) {
        Instant expiresAt = null;
        if (authorization.getRefreshToken() != null) {
            expiresAt = authorization.getRefreshToken().getToken().getExpiresAt();
        }
        if (expiresAt == null && authorization.getAccessToken() != null) {
            expiresAt = authorization.getAccessToken().getToken().getExpiresAt();
        }
        if (expiresAt == null) {
            return MIN_TTL;
        }
        Duration ttl = Duration.between(clock.instant(), expiresAt);
        return ttl.compareTo(MIN_TTL) < 0 ? MIN_TTL : ttl.plus(MIN_TTL);
    }

    private String principalClientKey(String principalName, String registeredClientId) {
        return prefix + ":session:principal:" + principalName + ":client:" + registeredClientId;
    }

    private String principalGlobalKey(String principalName) {
        return prefix + ":session:principal:" + principalName + ":global";
    }

    private String principalClientDeviceKey(String principalName, String registeredClientId, String deviceId) {
        return prefix + ":session:principal:" + principalName + ":client:" + registeredClientId + ":device:" + deviceId;
    }

    private String tenantKey(String tenantId) {
        return prefix + ":session:tenant:" + tenantId;
    }

    private String tenantPrincipalGlobalKey(String tenantId, String principalName) {
        return prefix + ":session:tenant:" + tenantId + ":principal:" + principalName + ":global";
    }

    private String tenantPrincipalClientKey(String tenantId, String principalName, String registeredClientId) {
        return prefix + ":session:tenant:" + tenantId + ":principal:" + principalName + ":client:" + registeredClientId;
    }

    private String tenantPrincipalClientDeviceKey(
            String tenantId,
            String principalName,
            String registeredClientId,
            String deviceId) {
        return prefix + ":session:tenant:" + tenantId + ":principal:" + principalName
                + ":client:" + registeredClientId + ":device:" + deviceId;
    }

    private String sessionKey(String authorizationId) {
        return prefix + ":session:id:" + authorizationId;
    }
}
