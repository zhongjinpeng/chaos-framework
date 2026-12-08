package com.chaos.authorization.actuate;

import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.kickout.AuthorizationSessionOperations;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.lang.Nullable;

/**
 * 授权会话查询与按用户/租户强制下线运维端点（默认关闭，由 {@code chaos.authorization.session-endpoint.enabled=true} 开启）。
 *
 * <p>输出中仅暴露脱敏后的会话元数据（不含任何令牌原文或摘要），支持按单条授权 ID、{@code (tenantId, userId)}
 * 或整个 {@code tenantId} 批量撤销授权并同步写入 JWT 黑名单。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Endpoint(id = "chaosAuthSessions")
public class AuthorizationSessionsEndpoint {

    /**
     * 单次查询会话摘要允许返回的最大条数，防止大租户或全量查询一次性反序列化过多 Redis 会话引发 OOM。
     */
    public static final int MAX_LIMIT = 500;

    private final AuthorizationSessionOperations sessionOperations;

    /**
     * 创建授权会话 Actuator 端点。
     *
     * @param sessionOperations 会话操作组件
     */
    public AuthorizationSessionsEndpoint(AuthorizationSessionOperations sessionOperations) {
        this.sessionOperations = Objects.requireNonNull(sessionOperations, "sessionOperations must not be null");
    }

    /**
     * 按默认上限查询指定租户和/或用户下的活跃会话摘要列表（兼容双参调用）。
     *
     * @param tenantId 租户 ID，可为空（但不可与 {@code userId} 同时为空）
     * @param userId 用户 ID，可为空（但不可与 {@code tenantId} 同时为空）
     * @return 活跃会话数量与脱敏摘要列表
     */
    public Map<String, Object> sessions(
            @Nullable String tenantId,
            @Nullable String userId) {
        return sessions(tenantId, userId, null);
    }

    /**
     * 查询指定租户和/或用户下的活跃会话摘要列表（单次最多返回 {@value #MAX_LIMIT} 条）。
     *
     * @param tenantId 租户 ID，可为空（但不可与 {@code userId} 同时为空）
     * @param userId 用户 ID，可为空（但不可与 {@code tenantId} 同时为空）
     * @param limit 单次返回条数上限（可选，取值 {@code 1..500}，超过 {@value #MAX_LIMIT} 时截断至 {@value #MAX_LIMIT}）
     * @return 活跃会话数量与脱敏摘要列表
     */
    @ReadOperation
    public Map<String, Object> sessions(
            @Nullable String tenantId,
            @Nullable String userId,
            @Nullable Integer limit) {
        boolean hasTenant = tenantId != null && !tenantId.isBlank();
        boolean hasUser = userId != null && !userId.isBlank();
        if (!hasTenant && !hasUser) {
            throw new IllegalArgumentException("At least one of tenantId or userId must be provided");
        }
        if (limit != null && limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1");
        }
        int effectiveLimit = limit == null ? MAX_LIMIT : Math.min(limit, MAX_LIMIT);
        Set<AuthorizationSession> matched = sessionOperations.findSessions(tenantId, userId, effectiveLimit);
        List<Map<String, Object>> items = matched.stream()
                .limit(effectiveLimit)
                .map(AuthorizationSessionsEndpoint::toSummary)
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tenantId", hasTenant ? tenantId.trim() : "");
        result.put("userId", hasUser ? userId.trim() : "");
        result.put("limit", effectiveLimit);
        result.put("count", items.size());
        result.put("sessions", items);
        return result;
    }

    /**
     * 按单条授权 ID、用户维度或租户维度强制下线活跃会话。
     *
     * @param tenantId 租户 ID，可为空
     * @param userId 用户 ID，可为空
     * @param authorizationId 授权 ID，可为空
     * @return 撤销模式与实际撤销会话数
     */
    @DeleteOperation
    public Map<String, Object> revoke(
            @Nullable String tenantId,
            @Nullable String userId,
            @Nullable String authorizationId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (authorizationId != null && !authorizationId.isBlank()) {
            boolean revoked = sessionOperations.revokeByAuthorizationId(authorizationId.trim(), "actuator_force_offline");
            result.put("mode", "authorization");
            result.put("authorizationId", authorizationId.trim());
            result.put("revoked", revoked ? 1 : 0);
            return result;
        }
        if (userId != null && !userId.isBlank()) {
            int count = sessionOperations.revokeByUser(tenantId, userId.trim(), "actuator_force_offline");
            result.put("mode", "user");
            result.put("tenantId", tenantId == null ? "" : tenantId.trim());
            result.put("userId", userId.trim());
            result.put("revoked", count);
            return result;
        }
        if (tenantId != null && !tenantId.isBlank()) {
            int count = sessionOperations.revokeByTenant(tenantId.trim(), "actuator_tenant_offline");
            result.put("mode", "tenant");
            result.put("tenantId", tenantId.trim());
            result.put("revoked", count);
            return result;
        }
        throw new IllegalArgumentException("At least one of authorizationId, userId, or tenantId must be provided");
    }

    private static Map<String, Object> toSummary(AuthorizationSession session) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("authorizationId", session.authorizationId());
        map.put("tenantId", session.tenantId());
        map.put("principalName", session.principalName());
        map.put("registeredClientId", session.registeredClientId());
        map.put("accessTokenExpiresAt", session.accessTokenExpiresAt());
        map.put("grantType", session.grantType());
        map.put("deviceId", session.deviceId());
        map.put("ip", session.ip());
        map.put("userAgent", session.userAgent());
        return map;
    }
}
