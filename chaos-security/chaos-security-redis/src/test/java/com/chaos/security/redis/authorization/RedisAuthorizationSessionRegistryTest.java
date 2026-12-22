package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * {@link RedisAuthorizationSessionRegistry} 单元测试。
 */
class RedisAuthorizationSessionRegistryTest {

    private final RegisteredClient client = RegisteredClient.withId("client-1")
            .clientId("chaos-client")
            .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
            .build();

    @Test
    void shouldSaveFindCleanStaleAndRemoveSessions() {
        InMemorySessionRedisTemplate redisTemplate = new InMemorySessionRedisTemplate();
        RedisAuthorizationSessionRegistry registry = new RedisAuthorizationSessionRegistry(
                redisTemplate, new ChaosAuthorizationProperties());

        OAuth2Authorization authWithDevice = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-1")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(
                        AuthorizationSessionAttributes.LOGIN_CONTEXT,
                        new AuthorizationLoginContext("password", "dev-1", "10.0.0.1", "ua"))
                .accessToken(new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER,
                        "access-1",
                        Instant.now(),
                        Instant.now().plusSeconds(300)))
                .refreshToken(new OAuth2RefreshToken(
                        "refresh-1",
                        Instant.now(),
                        Instant.now().plusSeconds(3600)))
                .build();

        registry.save(null);
        registry.save(authWithDevice);

        assertThat(registry.findByPrincipal("1001")).singleElement()
                .extracting(AuthorizationSession::authorizationId)
                .isEqualTo("auth-1");
        assertThat(registry.findByPrincipalAndClient("1001", "client-1")).singleElement()
                .extracting(AuthorizationSession::deviceId)
                .isEqualTo("dev-1");
        assertThat(registry.findByPrincipalClientAndDevice("1001", "client-1", "dev-1")).hasSize(1);
        assertThat(registry.findByPrincipalClientAndDevice("1001", "client-1", "  ")).isEmpty();

        // Simulate expired/missing session entry so readSessions cleans up stale set member.
        redisTemplate.values.remove("chaos:authorization:kickout:session:id:auth-1");
        assertThat(registry.findByPrincipal("1001")).isEmpty();
        assertThat(redisTemplate.zsets.get("chaos:authorization:kickout:zidx:session:principal:1001:global")).isEmpty();

        // Save again and test remove(authorization) and guards.
        registry.save(authWithDevice);
        registry.remove((OAuth2Authorization) null);
        registry.remove("", "client-1", "auth-1");
        registry.remove("1001", "client-1", "");
        registry.remove(authWithDevice);

        assertThat(registry.findByPrincipal("1001")).isEmpty();
        assertThat(registry.findByPrincipalAndClient("1001", "client-1")).isEmpty();
        assertThat(registry.findByPrincipalClientAndDevice("1001", "client-1", "dev-1")).isEmpty();
    }

    @Test
    void shouldIsolateSessionsAcrossTenantsInRedisIndices() {
        InMemorySessionRedisTemplate redisTemplate = new InMemorySessionRedisTemplate();
        RedisAuthorizationSessionRegistry registry = new RedisAuthorizationSessionRegistry(
                redisTemplate, new ChaosAuthorizationProperties());

        OAuth2Authorization authTenantA = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-a")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(com.chaos.security.api.auth.ChaosJwtClaims.TENANT_ID, "tenant-a")
                .attribute(AuthorizationSessionAttributes.LOGIN_CONTEXT,
                        new AuthorizationLoginContext("password", "dev-1", "10.0.0.1", "ua"))
                .accessToken(new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER, "access-a",
                        Instant.now(), Instant.now().plusSeconds(300)))
                .build();
        OAuth2Authorization authTenantB = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-b")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(com.chaos.security.api.auth.ChaosJwtClaims.TENANT_ID, "tenant-b")
                .attribute(AuthorizationSessionAttributes.LOGIN_CONTEXT,
                        new AuthorizationLoginContext("password", "dev-1", "10.0.0.2", "ua"))
                .accessToken(new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER, "access-b",
                        Instant.now(), Instant.now().plusSeconds(300)))
                .build();

        registry.save(authTenantA);
        registry.save(authTenantB);

        assertThat(registry.findByTenant("tenant-a"))
                .extracting(AuthorizationSession::authorizationId)
                .containsExactly("auth-a");
        assertThat(registry.findByTenantAndPrincipal("tenant-a", "1001"))
                .extracting(AuthorizationSession::authorizationId)
                .containsExactly("auth-a");
        assertThat(registry.findByTenantPrincipalAndClient("tenant-b", "1001", "client-1"))
                .extracting(AuthorizationSession::authorizationId)
                .containsExactly("auth-b");
        assertThat(registry.findByTenantPrincipalClientAndDevice("tenant-a", "1001", "client-1", "dev-1"))
                .extracting(AuthorizationSession::authorizationId)
                .containsExactly("auth-a");

        registry.remove(authTenantA);
        assertThat(registry.findByTenant("tenant-a")).isEmpty();
        assertThat(registry.findByTenant("tenant-b")).hasSize(1);
    }

    /**
     * 租户一直有人登录时，自然过期的会话也要从租户索引清除，不能依赖有人查询。
     */
    @Test
    void shouldPruneExpiredSessionsFromTenantIndexOnSave() {
        InMemorySessionRedisTemplate redisTemplate = new InMemorySessionRedisTemplate();
        Instant start = Instant.now();
        registryAt(redisTemplate, start).save(session("old", start.plusSeconds(300)));
        Instant later = start.plusSeconds(3600);
        registryAt(redisTemplate, later).save(session("new", later.plusSeconds(300)));

        assertThat(redisTemplate.zsets.get("chaos:authorization:kickout:zidx:session:tenant:tenant-a"))
                .containsOnlyKeys("new");
        assertThat(redisTemplate.sets).isEmpty();
    }

    @Test
    void shouldLimitTenantQueryAndRefillAfterSkippingStaleMembers() {
        InMemorySessionRedisTemplate redisTemplate = new InMemorySessionRedisTemplate();
        Instant now = Instant.now();
        RedisAuthorizationSessionRegistry registry = registryAt(redisTemplate, now);
        for (int i = 1; i <= 4; i++) {
            registry.save(session("auth-" + i, now.plusSeconds(300L * i)));
        }
        redisTemplate.values.remove("chaos:authorization:kickout:session:id:auth-1");

        assertThat(registry.findByTenant("tenant-a", 2))
                .extracting(AuthorizationSession::authorizationId).containsExactly("auth-2", "auth-3");
        assertThat(registry.findByTenant("tenant-a")).hasSize(3);
    }

    /**
     * 升级前写入的 SET 索引仍可查询和强制下线，正文已过期的成员顺手剔除。
     */
    @Test
    void shouldMergeAndRemoveLegacySetMembers() {
        InMemorySessionRedisTemplate redisTemplate = new InMemorySessionRedisTemplate();
        Instant now = Instant.now();
        RedisAuthorizationSessionRegistry registry = registryAt(redisTemplate, now);
        OAuth2Authorization legacy = session("legacy", now.plusSeconds(300));
        registry.save(legacy);
        redisTemplate.zsets.clear();
        String tenantKey = "chaos:authorization:kickout:session:tenant:tenant-a";
        redisTemplate.sets.put(tenantKey, new LinkedHashSet<>(Set.of("legacy", "expired")));
        registry.save(session("current", now.plusSeconds(300)));

        assertThat(registry.findByTenant("tenant-a"))
                .extracting(AuthorizationSession::authorizationId).containsExactly("current", "legacy");
        assertThat(redisTemplate.sets.get(tenantKey)).containsExactly("legacy");

        registry.remove(legacy);
        assertThat(registry.findByTenant("tenant-a"))
                .extracting(AuthorizationSession::authorizationId).containsExactly("current");
    }

    private RedisAuthorizationSessionRegistry registryAt(InMemorySessionRedisTemplate redisTemplate, Instant now) {
        return new RedisAuthorizationSessionRegistry(
                redisTemplate, new ChaosAuthorizationProperties(), Clock.fixed(now, ZoneOffset.UTC));
    }

    private OAuth2Authorization session(String id, Instant expiresAt) {
        return OAuth2Authorization.withRegisteredClient(client)
                .id(id)
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(com.chaos.security.api.auth.ChaosJwtClaims.TENANT_ID, "tenant-a")
                .accessToken(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-" + id,
                        expiresAt.minusSeconds(300), expiresAt))
                .build();
    }

    private static final class InMemorySessionRedisTemplate extends RedisTemplate<Object, Object> {

        private final Map<Object, Object> values = new HashMap<>();

        private final Map<Object, Set<Object>> sets = new HashMap<>();

        private final Map<Object, Map<Object, Double>> zsets = new HashMap<>();

        @Override
        @SuppressWarnings("unchecked")
        public ZSetOperations<Object, Object> opsForZSet() {
            return (ZSetOperations<Object, Object>) Proxy.newProxyInstance(
                    ZSetOperations.class.getClassLoader(),
                    new Class<?>[] {ZSetOperations.class},
                    (proxy, method, args) -> {
                        Map<Object, Double> members = zsets.computeIfAbsent(args[0], k -> new HashMap<>());
                        return switch (method.getName()) {
                            case "add" -> members.put(args[1], (Double) args[2]) == null;
                            case "remove" -> {
                                long removed = 0;
                                for (Object member : (Object[]) args[1]) {
                                    removed += members.remove(member) == null ? 0 : 1;
                                }
                                yield removed;
                            }
                            case "removeRangeByScore" -> {
                                int before = members.size();
                                members.values().removeIf(score ->
                                        score >= (Double) args[1] && score <= (Double) args[2]);
                                yield (long) before - members.size();
                            }
                            case "rangeByScore" -> members.entrySet().stream()
                                    .filter(entry -> entry.getValue() >= (Double) args[1]
                                            && entry.getValue() <= (Double) args[2])
                                    .sorted(Map.Entry.comparingByValue())
                                    .skip(args.length > 3 ? (Long) args[3] : 0)
                                    .limit(args.length > 4 ? (Long) args[4] : Long.MAX_VALUE)
                                    .map(Map.Entry::getKey)
                                    .collect(Collectors.toCollection(LinkedHashSet::new));
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
        }

        @Override
        @SuppressWarnings("unchecked")
        public ValueOperations<Object, Object> opsForValue() {
            return (ValueOperations<Object, Object>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[] {ValueOperations.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "set" -> {
                            values.put(args[0], args[1]);
                            yield null;
                        }
                        case "get" -> values.get(args[0]);
                        default -> null;
                    });
        }

        @Override
        @SuppressWarnings("unchecked")
        public SetOperations<Object, Object> opsForSet() {
            return (SetOperations<Object, Object>) Proxy.newProxyInstance(
                    SetOperations.class.getClassLoader(),
                    new Class<?>[] {SetOperations.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "add" -> {
                            Set<Object> members = sets.computeIfAbsent(args[0], k -> new LinkedHashSet<>());
                            long added = 0;
                            for (Object v : (Object[]) args[1]) {
                                if (members.add(v)) {
                                    added++;
                                }
                            }
                            yield added;
                        }
                        case "members" -> sets.getOrDefault(args[0], Set.of());
                        case "remove" -> {
                            Set<Object> members = sets.get(args[0]);
                            if (members == null) {
                                yield 0L;
                            }
                            long removed = 0;
                            for (Object v : (Object[]) args[1]) {
                                if (members.remove(v)) {
                                    removed++;
                                }
                            }
                            yield removed;
                        }
                        default -> null;
                    });
        }

        @Override
        public Boolean delete(Object key) {
            return values.remove(key) != null;
        }

        @Override
        public Boolean expire(Object key, Duration timeout) {
            return Boolean.TRUE;
        }
    }
}
