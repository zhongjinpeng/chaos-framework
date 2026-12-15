package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.security.api.auth.LoginUser;
import java.lang.reflect.Proxy;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

/**
 * Redis 授权存储测试。
 */
class RedisOAuth2AuthorizationServiceTest {

    /**
     * 同一个授权 ID 保存新 refresh token 时，应清理旧 refresh token 索引。
     */
    @Test
    void shouldRemoveOldRefreshTokenIndexWhenAuthorizationRotated() {
        InMemoryFullRedisTemplate redisTemplate = new InMemoryFullRedisTemplate();
        RedisOAuth2AuthorizationService service =
                new RedisOAuth2AuthorizationService(redisTemplate, new ChaosAuthorizationProperties());
        OAuth2Authorization first = authorization("auth-1", "access-1", "refresh-1", null, null);
        OAuth2Authorization second = authorization("auth-1", "access-2", "refresh-2", null, null);

        service.save(first);
        service.save(second);

        assertThat(redisTemplate.deletedKeys()).contains(
                RedisOAuth2AuthorizationService.tokenKey("chaos:authorization", "refresh_token", "refresh-1"),
                RedisOAuth2AuthorizationService.tokenKey("chaos:authorization", "access_token", "access-1")
        );
        assertThat(service.findByToken("refresh-1", OAuth2TokenType.REFRESH_TOKEN)).isNull();
        assertThat(service.findByToken("refresh-2", OAuth2TokenType.REFRESH_TOKEN)).isNotNull();
        assertThat(service.findByToken("access-2", OAuth2TokenType.ACCESS_TOKEN)).isNotNull();
        assertThat(service.findByToken("access-2", null)).isNotNull();
        assertThat(service.findByToken("refresh-2", null)).isNotNull();
        assertThat(service.findByToken("unknown", null)).isNull();
        assertThat(service.findByToken("", OAuth2TokenType.ACCESS_TOKEN)).isNull();
        assertThat(service.findByToken(null, OAuth2TokenType.ACCESS_TOKEN)).isNull();
        assertThat(service.findByToken("access-2", new OAuth2TokenType("custom"))).isNull();
    }

    @Test
    void shouldIndexQueryAndRemoveAcrossTenantClientAndDeviceDimensions() {
        InMemoryFullRedisTemplate redisTemplate = new InMemoryFullRedisTemplate();
        RedisOAuth2AuthorizationService service =
                new RedisOAuth2AuthorizationService(redisTemplate, new ChaosAuthorizationProperties());
        assertThat(service.isTenantIndexed()).isTrue();

        OAuth2Authorization tenantAuth = authorization("auth-t1", "acc-t1", "ref-t1", "tenant-a", "dev-1");
        service.save(tenantAuth);

        // 只认 token 摘要索引，明文 key 不能反查授权
        redisTemplate.opsForValue().set("chaos:authorization:token:access_token:plain", "auth-t1");
        assertThat(service.findByToken("plain", OAuth2TokenType.ACCESS_TOKEN)).isNull();

        assertThat(service.findIdsByTenant("tenant-a")).containsExactly("auth-t1");
        assertThat(service.findIdsByTenant(" ")).isEmpty();
        assertThat(service.findIdsByTenant(null)).isEmpty();

        assertThat(service.findIdsByTenantAndPrincipal("tenant-a", "1001")).containsExactly("auth-t1");
        assertThat(service.findIdsByTenantAndPrincipal("", "1001")).containsExactly("auth-t1");
        assertThat(service.findIdsByTenantAndPrincipal(null, "1001")).containsExactly("auth-t1");

        assertThat(service.findIdsByTenantPrincipalAndClient("tenant-a", "1001", "client-1")).containsExactly("auth-t1");
        assertThat(service.findIdsByTenantPrincipalAndClient(" ", "1001", "client-1")).containsExactly("auth-t1");

        assertThat(service.findIdsByTenantPrincipalClientAndDevice("tenant-a", "1001", "client-1", "dev-1"))
                .containsExactly("auth-t1");
        assertThat(service.findIdsByTenantPrincipalClientAndDevice("", "1001", "client-1", "dev-1"))
                .containsExactly("auth-t1");
        assertThat(service.findIdsByTenantPrincipalClientAndDevice("tenant-a", "1001", "client-1", " "))
                .isEmpty();
        assertThat(service.findIdsByPrincipalClientAndDevice("1001", "client-1", "")).isEmpty();

        service.remove(null);
        service.removeById("non-existent");
        service.removeById("auth-t1");

        assertThat(service.findById("auth-t1")).isNull();
        assertThat(service.findIdsByTenant("tenant-a")).isEmpty();
        assertThat(service.findIdsByTenantPrincipalClientAndDevice("tenant-a", "1001", "client-1", "dev-1")).isEmpty();
    }

    @Test
    void shouldCleanStalePrincipalIndicesAndHandleShortLivedAccessOnlyTokens() {
        InMemoryFullRedisTemplate redisTemplate = new InMemoryFullRedisTemplate();
        RedisOAuth2AuthorizationService service =
                new RedisOAuth2AuthorizationService(redisTemplate, new ChaosAuthorizationProperties());

        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("client-1")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .build();
        OAuth2AccessToken shortAccess = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "short-acc",
                Instant.now(),
                Instant.now().plusSeconds(10)
        );
        OAuth2Authorization shortAuth = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-short")
                .principalName("svc-1")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .accessToken(shortAccess)
                .build();
        service.save(shortAuth);
        assertThat(service.findIdsByPrincipal("svc-1")).containsExactly("auth-short");

        // 模拟正文已过期，清理残留索引
        redisTemplate.delete("chaos:authorization:authorization:auth-short");
        service.removePrincipalIndex("", "svc-1", "client-1", "");
        service.removePrincipalIndex("", "", "client-1", "auth-short");
        service.removePrincipalIndex("svc-1", "client-1", "auth-short");
        assertThat(service.findIdsByPrincipal("svc-1")).isEmpty();

        // 租户残留索引清理
        OAuth2Authorization tenantAuth = authorization("auth-stale", "acc-s", "ref-s", "tenant-b", null);
        service.save(tenantAuth);
        redisTemplate.delete("chaos:authorization:authorization:auth-stale");
        service.removePrincipalIndex("tenant-b", "1001", "client-1", "auth-stale");
        assertThat(service.findIdsByTenant("tenant-b")).isEmpty();
        assertThat(service.findIdsByTenantPrincipalAndClient("tenant-b", "1001", "client-1")).isEmpty();
    }

    /**
     * 授权正文按 TTL 自然过期（不经 remove）后，维度索引不应再返回该授权，且写入/读取应把过期成员剔除出索引。
     */
    @Test
    void shouldPruneIndicesOfAuthorizationsExpiredByTtl() {
        InMemoryFullRedisTemplate redisTemplate = new InMemoryFullRedisTemplate();
        MutableClock clock = new MutableClock(Instant.now());
        RedisOAuth2AuthorizationService service =
                new RedisOAuth2AuthorizationService(redisTemplate, new ChaosAuthorizationProperties(), clock);

        service.save(authorization("auth-old", "acc-old", "ref-old", "tenant-a", "dev-1"));
        assertThat(service.findIdsByTenant("tenant-a")).containsExactly("auth-old");

        // refresh token 7200s，授权 TTL 再加 1 分钟；推进到过期之后并模拟 Redis 按 TTL 删除正文
        clock.advance(Duration.ofHours(3));
        redisTemplate.delete("chaos:authorization:authorization:auth-old");

        assertThat(service.findIdsByTenant("tenant-a")).isEmpty();
        assertThat(service.findIdsByTenantAndPrincipal("tenant-a", "1001")).isEmpty();
        assertThat(service.findIdsByPrincipal("1001")).isEmpty();
        assertThat(service.findIdsByPrincipalClientAndDevice("1001", "client-1", "dev-1")).isEmpty();

        // 同租户新登录续期索引时，旧成员不会被续期带活
        service.save(authorization("auth-new", "acc-new", "ref-new", "tenant-a", null));
        assertThat(service.findIdsByTenant("tenant-a")).containsExactly("auth-new");
        assertThat(redisTemplate.zsetMembers("chaos:authorization:zidx:tenant:tenant-a")).containsExactly("auth-new");
    }

    /**
     * 升级前写入的旧版 SET 索引仍可读，但正文已不存在的残留成员会被过滤并剔除。
     */
    @Test
    void shouldReadLegacySetIndicesTolerantly() {
        InMemoryFullRedisTemplate redisTemplate = new InMemoryFullRedisTemplate();
        RedisOAuth2AuthorizationService service =
                new RedisOAuth2AuthorizationService(redisTemplate, new ChaosAuthorizationProperties());
        service.save(authorization("auth-live", "acc-l", "ref-l", null, null));
        redisTemplate.opsForSet().add("chaos:authorization:principal:1001:global", "auth-live");
        redisTemplate.opsForSet().add("chaos:authorization:principal:1001:global", "auth-gone");

        assertThat(service.findIdsByPrincipal("1001")).containsExactly("auth-live");
        assertThat(redisTemplate.opsForSet().members("chaos:authorization:principal:1001:global"))
                .containsExactly("auth-live");

        service.removeById("auth-live");
        assertThat(service.findIdsByPrincipal("1001")).isEmpty();
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static final class InMemoryFullRedisTemplate extends RedisTemplate<Object, Object> {

        private final Map<Object, Object> values = new HashMap<>();

        private final Map<Object, Set<Object>> sets = new HashMap<>();

        private final Map<Object, Map<Object, Double>> zsets = new HashMap<>();

        private final List<Object> deletedKeys = new ArrayList<>();

        private Set<Object> zsetMembers(Object key) {
            Map<Object, Double> bucket = zsets.get(key);
            return bucket == null ? Set.of() : new LinkedHashSet<>(bucket.keySet());
        }

        @Override
        @SuppressWarnings("unchecked")
        public ZSetOperations<Object, Object> opsForZSet() {
            return (ZSetOperations<Object, Object>) Proxy.newProxyInstance(
                    ZSetOperations.class.getClassLoader(),
                    new Class<?>[]{ZSetOperations.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("add".equals(name) && args != null && args.length == 3) {
                            zsets.computeIfAbsent(args[0], k -> new LinkedHashMap<>())
                                    .put(args[1], (Double) args[2]);
                            return true;
                        }
                        if ("remove".equals(name) && args != null && args.length == 2) {
                            Map<Object, Double> bucket = zsets.get(args[0]);
                            long removed = 0;
                            if (bucket != null) {
                                for (Object item : (Object[]) args[1]) {
                                    if (bucket.remove(item) != null) {
                                        removed++;
                                    }
                                }
                            }
                            return removed;
                        }
                        if ("removeRangeByScore".equals(name) && args != null && args.length == 3) {
                            Map<Object, Double> bucket = zsets.get(args[0]);
                            if (bucket == null) {
                                return 0L;
                            }
                            double min = (Double) args[1];
                            double max = (Double) args[2];
                            int before = bucket.size();
                            bucket.values().removeIf(score -> score >= min && score <= max);
                            return (long) (before - bucket.size());
                        }
                        if ("rangeByScore".equals(name) && args != null && args.length == 3) {
                            Map<Object, Double> bucket = zsets.get(args[0]);
                            Set<Object> result = new LinkedHashSet<>();
                            if (bucket != null) {
                                double min = (Double) args[1];
                                double max = (Double) args[2];
                                bucket.forEach((member, score) -> {
                                    if (score >= min && score <= max) {
                                        result.add(member);
                                    }
                                });
                            }
                            return result;
                        }
                        return defaultValue(method.getReturnType());
                    }
            );
        }

        @Override
        public Boolean hasKey(Object key) {
            return values.containsKey(key) || sets.containsKey(key) || zsets.containsKey(key);
        }

        @Override
        @SuppressWarnings("unchecked")
        public ValueOperations<Object, Object> opsForValue() {
            return (ValueOperations<Object, Object>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        if ("set".equals(method.getName()) && args != null && args.length >= 2) {
                            values.put(args[0], args[1]);
                            return null;
                        }
                        if ("get".equals(method.getName()) && args != null && args.length == 1) {
                            return values.get(args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    }
            );
        }

        @Override
        @SuppressWarnings("unchecked")
        public SetOperations<Object, Object> opsForSet() {
            return (SetOperations<Object, Object>) Proxy.newProxyInstance(
                    SetOperations.class.getClassLoader(),
                    new Class<?>[]{SetOperations.class},
                    (proxy, method, args) -> {
                        if ("add".equals(method.getName()) && args != null && args.length >= 2) {
                            Set<Object> bucket = sets.computeIfAbsent(args[0], k -> new LinkedHashSet<>());
                            Object second = args[1];
                            long added = 0;
                            if (second instanceof Object[] array) {
                                for (Object item : array) {
                                    if (bucket.add(item)) {
                                        added++;
                                    }
                                }
                            } else if (bucket.add(second)) {
                                added = 1;
                            }
                            return added;
                        }
                        if ("remove".equals(method.getName()) && args != null && args.length >= 2) {
                            Set<Object> bucket = sets.get(args[0]);
                            if (bucket == null) {
                                return 0L;
                            }
                            Object second = args[1];
                            long removed = 0;
                            if (second instanceof Object[] array) {
                                for (Object item : array) {
                                    if (bucket.remove(item)) {
                                        removed++;
                                    }
                                }
                            } else if (bucket.remove(second)) {
                                removed = 1;
                            }
                            return removed;
                        }
                        if ("members".equals(method.getName()) && args != null && args.length == 1) {
                            Set<Object> bucket = sets.get(args[0]);
                            return bucket == null ? Set.of() : new LinkedHashSet<>(bucket);
                        }
                        return defaultValue(method.getReturnType());
                    }
            );
        }

        @Override
        public Boolean delete(Object key) {
            deletedKeys.add(key);
            boolean removedVal = values.remove(key) != null;
            boolean removedSet = sets.remove(key) != null;
            boolean removedZset = zsets.remove(key) != null;
            return removedVal || removedSet || removedZset;
        }

        @Override
        public Boolean expire(Object key, Duration timeout) {
            return true;
        }

        private List<Object> deletedKeys() {
            return deletedKeys;
        }

        private Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == long.class || type == int.class || type == short.class || type == byte.class) {
                return 0;
            }
            return null;
        }
    }

    private static OAuth2Authorization authorization(
            String authorizationId,
            String accessTokenValue,
            String refreshTokenValue,
            String tenantId,
            String deviceId) {
        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("client-1")
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .tokenSettings(TokenSettings.builder().reuseRefreshTokens(false).build())
                .build();
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                accessTokenValue,
                Instant.now(),
                Instant.now().plusSeconds(3600)
        );
        OAuth2RefreshToken refreshToken = new OAuth2RefreshToken(
                refreshTokenValue,
                Instant.now(),
                Instant.now().plusSeconds(7200)
        );
        OAuth2Authorization.Builder builder = OAuth2Authorization.withRegisteredClient(client)
                .id(authorizationId)
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .accessToken(accessToken)
                .refreshToken(refreshToken);
        if (tenantId != null) {
            LoginUser loginUser = new LoginUser("1001", "alice", tenantId, Set.of("user"), Set.of());
            builder.attribute(Principal.class.getName(), new LoginUserAuthenticationToken(loginUser));
        }
        if (deviceId != null) {
            builder.attribute(AuthorizationSessionAttributes.LOGIN_CONTEXT,
                    new AuthorizationLoginContext("password", deviceId, "127.0.0.1", "JUnit"));
        }
        return builder.build();
    }
}
