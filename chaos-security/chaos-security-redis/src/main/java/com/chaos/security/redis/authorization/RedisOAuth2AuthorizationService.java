package com.chaos.security.redis.authorization;

import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.session.AuthorizationLoginContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.oauth2.core.OAuth2DeviceCode;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.OAuth2UserCode;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;

/**
 * 基于 Redis 的 OAuth2Authorization 存储服务（支持多租户维度索引与无租户兼容查询）。
 *
 * <p>租户/用户/客户端/设备维度的授权 ID 索引使用 ZSET（{@code <prefix>:zidx:...}），成员分值为该授权正文的
 * 过期时间（epoch 毫秒）。授权正文按 TTL 自然过期时不会触发 {@link #remove}，因此每次写入与读取都会
 * {@code ZREMRANGEBYSCORE} 清掉已过期成员，读取只返回未过期成员，索引规模与在线授权数同阶，
 * 不会因为长期活跃的用户/租户不断续期而无限增长。</p>
 *
 * <p>兼容：1.0.0 写入的旧版 SET 索引（{@code <prefix>:principal:...}、{@code <prefix>:tenant:...}）不再写入，
 * 读取时仍会合并，并按授权正文是否存在逐个过滤、顺手剔除残留成员；旧 SET 不再被续期，
 * 最迟在其原 TTL 到期后由 Redis 自动删除，无需停机迁移。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisOAuth2AuthorizationService implements OAuth2AuthorizationService {

    private static final Duration MIN_TTL = Duration.ofMinutes(1);

    private final RedisTemplate<Object, Object> redisTemplate;

    private final String prefix;

    private final Clock clock;

    /**
     * 创建 Redis 授权存储服务。
     */
    public RedisOAuth2AuthorizationService(
            RedisTemplate<Object, Object> redisTemplate,
            ChaosAuthorizationProperties properties) {
        this(redisTemplate, properties, Clock.systemUTC());
    }

    /**
     * 创建 Redis 授权存储服务（可注入时钟，用于索引过期判断）。
     */
    public RedisOAuth2AuthorizationService(
            RedisTemplate<Object, Object> redisTemplate,
            ChaosAuthorizationProperties properties,
            Clock clock) {
        this.redisTemplate = redisTemplate;
        this.prefix = RedisKeyPrefixes.normalize(properties.getToken().getRedisKeyPrefix(), "chaos:authorization");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 标记当前存储原生支持租户隔离维度索引。
     */
    public boolean isTenantIndexed() {
        return true;
    }

    /**
     * 保存授权对象并建立 token、租户、用户和客户端索引。
     */
    @Override
    public void save(OAuth2Authorization authorization) {
        OAuth2Authorization existing = findById(authorization.getId());
        if (existing != null) {
            deleteAllTokenIndices(existing);
        }
        Duration authTtl = authorizationTtl(authorization);
        redisTemplate.opsForValue().set(authorizationKey(authorization.getId()), authorization, authTtl);
        indexAllTokens(authorization, authTtl);
        indexPrincipal(authorization, authTtl);
    }

    /**
     * 删除授权对象及其相关索引。
     */
    @Override
    public void remove(OAuth2Authorization authorization) {
        if (authorization == null) {
            return;
        }
        redisTemplate.delete(authorizationKey(authorization.getId()));
        deleteAllTokenIndices(authorization);
        for (String indexKey : principalIndexKeys(authorization)) {
            removeIndexMember(indexKey, authorization.getId());
        }
    }

    /**
     * 根据授权 ID 查询授权对象。
     */
    @Override
    public OAuth2Authorization findById(String id) {
        Object value = StaleValueReader.read(redisTemplate, authorizationKey(id));
        return value instanceof OAuth2Authorization authorization ? authorization : null;
    }

    /**
     * 根据 token 查询授权对象。
     */
    @Override
    public OAuth2Authorization findByToken(String token, OAuth2TokenType tokenType) {
        String authorizationId = authorizationIdByToken(token, tokenType);
        return authorizationId == null ? null : findById(authorizationId);
    }

    /**
     * 查询指定租户下的全部授权 ID 集合。
     */
    public Set<String> findIdsByTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return Set.of();
        }
        return readIndex(tenantKey(tenantId.trim()));
    }

    /**
     * 查询指定租户和用户下的授权 ID 集合；当 {@code tenantId} 为空时回退至无租户全局索引。
     */
    public Set<String> findIdsByTenantAndPrincipal(String tenantId, String principalName) {
        if (tenantId == null || tenantId.isBlank()) {
            return findIdsByPrincipal(principalName);
        }
        return readIndex(tenantPrincipalGlobalKey(tenantId.trim(), principalName));
    }

    /**
     * 查询指定租户、用户和客户端下的授权 ID 集合。
     */
    public Set<String> findIdsByTenantPrincipalAndClient(
            String tenantId,
            String principalName,
            String registeredClientId) {
        if (tenantId == null || tenantId.isBlank()) {
            return findIdsByPrincipalAndClient(principalName, registeredClientId);
        }
        return readIndex(tenantPrincipalClientKey(tenantId.trim(), principalName, registeredClientId));
    }

    /**
     * 查询指定租户、用户、客户端和设备下的授权 ID 集合。
     */
    public Set<String> findIdsByTenantPrincipalClientAndDevice(
            String tenantId,
            String principalName,
            String registeredClientId,
            String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Set.of();
        }
        if (tenantId == null || tenantId.isBlank()) {
            return findIdsByPrincipalClientAndDevice(principalName, registeredClientId, deviceId);
        }
        return readIndex(tenantPrincipalClientDeviceKey(tenantId.trim(), principalName, registeredClientId, deviceId));
    }

    /**
     * 查询指定用户在指定客户端下的授权 ID 集合。
     */
    public Set<String> findIdsByPrincipalAndClient(String principalName, String registeredClientId) {
        return readIndex(principalClientKey(principalName, registeredClientId));
    }

    /**
     * 查询指定用户在指定客户端和设备下的授权 ID 集合。
     */
    public Set<String> findIdsByPrincipalClientAndDevice(
            String principalName,
            String registeredClientId,
            String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Set.of();
        }
        return readIndex(principalClientDeviceKey(principalName, registeredClientId, deviceId));
    }

    /**
     * 查询指定用户的全部授权 ID 集合。
     */
    public Set<String> findIdsByPrincipal(String principalName) {
        return readIndex(principalGlobalKey(principalName));
    }

    /**
     * 根据授权 ID 删除授权。
     */
    public void removeById(String authorizationId) {
        OAuth2Authorization authorization = findById(authorizationId);
        if (authorization != null) {
            remove(authorization);
        }
    }

    /**
     * 删除指定授权 ID 的用户索引（兼容无租户调用）。
     */
    public void removePrincipalIndex(String principalName, String registeredClientId, String authorizationId) {
        removePrincipalIndex("", principalName, registeredClientId, authorizationId);
    }

    /**
     * 删除指定授权 ID 的租户与用户索引。
     *
     * <p>当授权对象已经过期或被外部清理时，互踢流程仍可用该方法清除残留索引。</p>
     */
    public void removePrincipalIndex(
            String tenantId,
            String principalName,
            String registeredClientId,
            String authorizationId) {
        if (principalName == null || principalName.isBlank()
                || authorizationId == null || authorizationId.isBlank()) {
            return;
        }
        removeIndexMember(principalGlobalKey(principalName), authorizationId);
        if (registeredClientId != null && !registeredClientId.isBlank()) {
            removeIndexMember(principalClientKey(principalName, registeredClientId), authorizationId);
        }
        if (tenantId != null && !tenantId.isBlank()) {
            String normalizedTenant = tenantId.trim();
            removeIndexMember(tenantKey(normalizedTenant), authorizationId);
            removeIndexMember(tenantPrincipalGlobalKey(normalizedTenant, principalName), authorizationId);
            if (registeredClientId != null && !registeredClientId.isBlank()) {
                removeIndexMember(
                        tenantPrincipalClientKey(normalizedTenant, principalName, registeredClientId), authorizationId);
            }
        }
    }

    /**
     * 根据 token 反查授权 ID。
     */
    private String authorizationIdByToken(String token, OAuth2TokenType tokenType) {
        if (token == null || token.isBlank()) {
            return null;
        }
        if (tokenType == null) {
            for (String candidateType : new String[] {
                    OAuth2ParameterNames.ACCESS_TOKEN,
                    OAuth2ParameterNames.REFRESH_TOKEN,
                    OAuth2ParameterNames.CODE,
                    OAuth2ParameterNames.STATE,
                    OidcParameterNames.ID_TOKEN,
                    OAuth2ParameterNames.USER_CODE,
                    OAuth2ParameterNames.DEVICE_CODE
            }) {
                String authorizationId = resolveTokenAuthorizationId(candidateType, token);
                if (authorizationId != null) {
                    return authorizationId;
                }
            }
            return null;
        }
        if (OAuth2TokenType.ACCESS_TOKEN.equals(tokenType)) {
            return resolveTokenAuthorizationId(OAuth2ParameterNames.ACCESS_TOKEN, token);
        }
        if (OAuth2TokenType.REFRESH_TOKEN.equals(tokenType)) {
            return resolveTokenAuthorizationId(OAuth2ParameterNames.REFRESH_TOKEN, token);
        }
        return resolveTokenAuthorizationId(tokenType.getValue(), token);
    }

    private String resolveTokenAuthorizationId(String tokenType, String rawToken) {
        return tokenAuthorizationId(tokenKey(tokenType, rawToken));
    }

    private String tokenAuthorizationId(String key) {
        Object value = redisTemplate.opsForValue().get(key);
        return value instanceof String id ? id : null;
    }

    private void indexAllTokens(OAuth2Authorization authorization, Duration authTtl) {
        indexToken(authorization, OAuth2ParameterNames.ACCESS_TOKEN, authorization.getAccessToken());
        indexToken(authorization, OAuth2ParameterNames.REFRESH_TOKEN, authorization.getRefreshToken());
        indexToken(authorization, OAuth2ParameterNames.CODE, authorization.getToken(OAuth2AuthorizationCode.class));
        indexToken(authorization, OidcParameterNames.ID_TOKEN, authorization.getToken(OidcIdToken.class));
        indexToken(authorization, OAuth2ParameterNames.USER_CODE, authorization.getToken(OAuth2UserCode.class));
        indexToken(authorization, OAuth2ParameterNames.DEVICE_CODE, authorization.getToken(OAuth2DeviceCode.class));
        String state = authorization.getAttribute(OAuth2ParameterNames.STATE);
        if (state != null && !state.isBlank()) {
            redisTemplate.opsForValue().set(tokenKey(OAuth2ParameterNames.STATE, state), authorization.getId(), authTtl);
        }
    }

    private void deleteAllTokenIndices(OAuth2Authorization authorization) {
        deleteTokenIndex(OAuth2ParameterNames.ACCESS_TOKEN, authorization.getAccessToken());
        deleteTokenIndex(OAuth2ParameterNames.REFRESH_TOKEN, authorization.getRefreshToken());
        deleteTokenIndex(OAuth2ParameterNames.CODE, authorization.getToken(OAuth2AuthorizationCode.class));
        deleteTokenIndex(OidcParameterNames.ID_TOKEN, authorization.getToken(OidcIdToken.class));
        deleteTokenIndex(OAuth2ParameterNames.USER_CODE, authorization.getToken(OAuth2UserCode.class));
        deleteTokenIndex(OAuth2ParameterNames.DEVICE_CODE, authorization.getToken(OAuth2DeviceCode.class));
        String state = authorization.getAttribute(OAuth2ParameterNames.STATE);
        if (state != null && !state.isBlank()) {
            redisTemplate.delete(tokenKey(OAuth2ParameterNames.STATE, state));
        }
    }

    private void indexToken(
            OAuth2Authorization authorization,
            String tokenType,
            OAuth2Authorization.Token<? extends OAuth2Token> token) {
        if (token == null || token.getToken() == null || token.getToken().getTokenValue() == null) {
            return;
        }
        redisTemplate.opsForValue().set(
                tokenKey(tokenType, token.getToken().getTokenValue()),
                authorization.getId(),
                tokenTtl(token));
    }

    private void deleteTokenIndex(String tokenType, OAuth2Authorization.Token<? extends OAuth2Token> token) {
        if (token == null || token.getToken() == null || token.getToken().getTokenValue() == null) {
            return;
        }
        redisTemplate.delete(tokenKey(tokenType, token.getToken().getTokenValue()));
    }

    private void indexPrincipal(OAuth2Authorization authorization, Duration ttl) {
        Instant now = clock.instant();
        double expiresAtScore = now.plus(ttl).toEpochMilli();
        for (String indexKey : principalIndexKeys(authorization)) {
            String zsetKey = zsetIndexKey(indexKey);
            pruneExpired(zsetKey, now);
            redisTemplate.opsForZSet().add(zsetKey, authorization.getId(), expiresAtScore);
            extendExpire(zsetKey, ttl);
        }
    }

    /**
     * 计算授权对象所属的全部维度索引键（旧版 SET 键名，ZSET 键由 {@link #zsetIndexKey} 派生）。
     */
    private List<String> principalIndexKeys(OAuth2Authorization authorization) {
        String principalName = authorization.getPrincipalName();
        String clientId = authorization.getRegisteredClientId();
        List<String> keys = new ArrayList<>();
        keys.add(principalClientKey(principalName, clientId));
        keys.add(principalGlobalKey(principalName));
        AuthorizationLoginContext loginContext = AuthorizationLoginContext.fromAttributes(authorization.getAttributes());
        if (loginContext.hasDeviceId()) {
            keys.add(principalClientDeviceKey(principalName, clientId, loginContext.deviceId()));
        }
        String tenantId = AuthorizationSession.resolveTenantId(authorization);
        if (!tenantId.isEmpty()) {
            keys.add(tenantKey(tenantId));
            keys.add(tenantPrincipalGlobalKey(tenantId, principalName));
            keys.add(tenantPrincipalClientKey(tenantId, principalName, clientId));
            if (loginContext.hasDeviceId()) {
                keys.add(tenantPrincipalClientDeviceKey(tenantId, principalName, clientId, loginContext.deviceId()));
            }
        }
        return keys;
    }

    /**
     * 单调延长共享索引的过期时间，防止短生命期会话覆盖并缩短同用户/同租户长生命期会话的索引 TTL。
     *
     * <p>续期不会让已过期成员滞留：成员按分值（授权过期时间）在每次读写时被剔除。</p>
     */
    private void extendExpire(String key, Duration ttl) {
        long targetSeconds = Math.max(1L, ttl.toSeconds());
        try {
            Long currentSeconds = redisTemplate.getExpire(key, TimeUnit.SECONDS);
            if (currentSeconds != null && currentSeconds >= targetSeconds) {
                return;
            }
        } catch (RuntimeException ignored) {
            // 测试替身未实现 getExpire 时退化为直接设置 TTL
        }
        redisTemplate.expire(key, ttl);
    }

    private void pruneExpired(String zsetKey, Instant now) {
        redisTemplate.opsForZSet().removeRangeByScore(zsetKey, Double.NEGATIVE_INFINITY, now.toEpochMilli());
    }

    private void removeIndexMember(String indexKey, String authorizationId) {
        redisTemplate.opsForZSet().remove(zsetIndexKey(indexKey), authorizationId);
        redisTemplate.opsForSet().remove(indexKey, authorizationId);
    }

    /**
     * 读取维度索引：ZSET 中未过期成员，合并旧版 SET 中授权正文仍存在的成员（不存在的顺手剔除）。
     */
    private Set<String> readIndex(String indexKey) {
        Instant now = clock.instant();
        String zsetKey = zsetIndexKey(indexKey);
        pruneExpired(zsetKey, now);
        Set<String> result = new LinkedHashSet<>();
        Set<Object> live = redisTemplate.opsForZSet().rangeByScore(zsetKey, now.toEpochMilli(), Double.POSITIVE_INFINITY);
        if (live != null) {
            live.stream().filter(Objects::nonNull).map(Object::toString).forEach(result::add);
        }
        Set<Object> legacyMembers = redisTemplate.opsForSet().members(indexKey);
        if (legacyMembers != null) {
            for (Object member : legacyMembers) {
                if (member == null) {
                    continue;
                }
                String authorizationId = member.toString();
                if (Boolean.TRUE.equals(redisTemplate.hasKey(authorizationKey(authorizationId)))) {
                    result.add(authorizationId);
                } else {
                    redisTemplate.opsForSet().remove(indexKey, authorizationId);
                }
            }
        }
        return result.isEmpty() ? Set.of() : result;
    }

    private Duration authorizationTtl(OAuth2Authorization authorization) {
        Instant maxExpiresAt = maxInstant(
                tokenExpiresAt(authorization.getRefreshToken()),
                tokenExpiresAt(authorization.getAccessToken()),
                tokenExpiresAt(authorization.getToken(OAuth2AuthorizationCode.class)),
                tokenExpiresAt(authorization.getToken(OidcIdToken.class)),
                tokenExpiresAt(authorization.getToken(OAuth2UserCode.class)),
                tokenExpiresAt(authorization.getToken(OAuth2DeviceCode.class)));
        if (maxExpiresAt == null) {
            return MIN_TTL;
        }
        Duration ttl = Duration.between(clock.instant(), maxExpiresAt);
        return ttl.compareTo(MIN_TTL) < 0 ? MIN_TTL : ttl.plus(MIN_TTL);
    }

    private static Instant tokenExpiresAt(OAuth2Authorization.Token<? extends OAuth2Token> token) {
        return token == null || token.getToken() == null ? null : token.getToken().getExpiresAt();
    }

    private static Instant maxInstant(Instant... candidates) {
        Instant max = null;
        for (Instant candidate : candidates) {
            if (candidate != null && (max == null || candidate.isAfter(max))) {
                max = candidate;
            }
        }
        return max;
    }

    private Duration tokenTtl(OAuth2Authorization.Token<? extends OAuth2Token> token) {
        Instant expiresAt = token.getToken().getExpiresAt();
        if (expiresAt == null) {
            return MIN_TTL;
        }
        Duration ttl = Duration.between(clock.instant(), expiresAt);
        return ttl.compareTo(MIN_TTL) < 0 ? MIN_TTL : ttl.plus(MIN_TTL);
    }

    private String authorizationKey(String authorizationId) {
        return prefix + ":authorization:" + authorizationId;
    }

    static String tokenKey(String prefix, String tokenType, String tokenValue) {
        return prefix + ":token:" + tokenType + ":sha256:" + sha256Hex(tokenValue);
    }

    private String tokenKey(String tokenType, String tokenValue) {
        return tokenKey(prefix, tokenType, tokenValue);
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }

    /**
     * 由旧版 SET 索引键派生 ZSET 索引键：{@code <prefix>:principal:...} 对应 {@code <prefix>:zidx:principal:...}。
     * 独立的 {@code zidx} 段保证与旧 SET 键永不同名（同名不同类型会触发 WRONGTYPE）。
     */
    private String zsetIndexKey(String legacyIndexKey) {
        return prefix + ":zidx" + legacyIndexKey.substring(prefix.length());
    }

    private String principalClientKey(String principalName, String registeredClientId) {
        return prefix + ":principal:" + principalName + ":client:" + registeredClientId;
    }

    private String principalGlobalKey(String principalName) {
        return prefix + ":principal:" + principalName + ":global";
    }

    private String principalClientDeviceKey(String principalName, String registeredClientId, String deviceId) {
        return prefix + ":principal:" + principalName + ":client:" + registeredClientId + ":device:" + deviceId;
    }

    private String tenantKey(String tenantId) {
        return prefix + ":tenant:" + tenantId;
    }

    private String tenantPrincipalGlobalKey(String tenantId, String principalName) {
        return prefix + ":tenant:" + tenantId + ":principal:" + principalName + ":global";
    }

    private String tenantPrincipalClientKey(String tenantId, String principalName, String registeredClientId) {
        return prefix + ":tenant:" + tenantId + ":principal:" + principalName + ":client:" + registeredClientId;
    }

    private String tenantPrincipalClientDeviceKey(
            String tenantId,
            String principalName,
            String registeredClientId,
            String deviceId) {
        return prefix + ":tenant:" + tenantId + ":principal:" + principalName
                + ":client:" + registeredClientId + ":device:" + deviceId;
    }
}
