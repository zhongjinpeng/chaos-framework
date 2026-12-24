package com.chaos.redis.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link RedisJsonOperations} 测试：用 Map 模拟 Redis 字符串值。
 *
 * @author Michael
 * @since 4.3.0
 */
class RedisJsonOperationsTest {

    private final Map<String, String> redis = new HashMap<>();

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);

    private final StringRedisTemplate template = mock(StringRedisTemplate.class);

    private final RedisJsonOperations operations;

    RedisJsonOperationsTest() {
        when(template.opsForValue()).thenReturn(values);
        org.mockito.Mockito.doAnswer(invocation -> redis.put(invocation.getArgument(0), invocation.getArgument(1)))
                .when(values).set(anyString(), anyString());
        org.mockito.Mockito.doAnswer(invocation -> redis.put(invocation.getArgument(0), invocation.getArgument(1)))
                .when(values).set(anyString(), anyString(), any(Duration.class));
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(invocation -> redis.putIfAbsent(invocation.getArgument(0), invocation.getArgument(1)) == null);
        when(values.get(any())).thenAnswer(invocation -> redis.get((String) invocation.getArgument(0)));
        when(values.multiGet(any())).thenAnswer(invocation -> {
            List<String> keys = invocation.getArgument(0);
            return keys.stream().map(redis::get).toList();
        });
        when(template.delete(anyString())).thenAnswer(invocation -> redis.remove((String) invocation.getArgument(0)) != null);
        operations = new RedisJsonOperations(template, JsonMapper.builder().build());
    }

    record Tenant(String tenantId, String status, long version) {
    }

    @Test
    void shouldRoundTripObjectsAsJson() {
        operations.set("iam:tenant:descriptor:t1", new Tenant("t1", "ACTIVE", 9_007_199_254_740_993L));

        assertThat(redis.get("iam:tenant:descriptor:t1"))
                .isEqualTo("{\"tenantId\":\"t1\",\"status\":\"ACTIVE\",\"version\":9007199254740993}");
        assertThat(operations.get("iam:tenant:descriptor:t1", Tenant.class))
                .contains(new Tenant("t1", "ACTIVE", 9_007_199_254_740_993L));
        assertThat(operations.get("missing", Tenant.class)).isEmpty();
    }

    @Test
    void shouldReadGenericTypes() {
        operations.set("policies", List.of(new Tenant("t1", "ACTIVE", 1), new Tenant("t2", "DISABLED", 2)), Duration.ofMinutes(5));

        assertThat(operations.get("policies", new TypeReference<List<Tenant>>() { }))
                .hasValueSatisfying(list -> assertThat(list).extracting(Tenant::tenantId).containsExactly("t1", "t2"));
        verify(values).set(anyString(), anyString(), org.mockito.ArgumentMatchers.eq(Duration.ofMinutes(5)));
    }

    @Test
    void shouldTreatUnreadableValuesAsMissing() {
        redis.put("broken", "not-json");
        redis.put("old-shape", "{\"tenantId\":\"t1\",\"version\":\"abc\"}");

        assertThat(operations.get("broken", Tenant.class)).isEmpty();
        assertThat(operations.get("old-shape", Tenant.class)).isEmpty();
    }

    @Test
    void shouldMultiGetInRequestedOrderSkippingMissingAndBroken() {
        operations.set("a", new Tenant("a", "ACTIVE", 1));
        operations.set("c", new Tenant("c", "ACTIVE", 3));
        redis.put("b", "not-json");

        Map<String, Tenant> result = operations.multiGet(List.of("c", "b", "a", "x"), Tenant.class);

        assertThat(result.keySet()).containsExactly("c", "a");
        assertThat(operations.multiGet(List.of(), Tenant.class)).isEmpty();
    }

    @Test
    void shouldSetIfAbsentAndDelete() {
        assertThat(operations.setIfAbsent("lock-free", new Tenant("t1", "ACTIVE", 1), Duration.ofSeconds(30))).isTrue();
        assertThat(operations.setIfAbsent("lock-free", new Tenant("t2", "ACTIVE", 1), Duration.ofSeconds(30))).isFalse();
        assertThat(operations.delete("lock-free")).isTrue();
        assertThat(operations.delete("lock-free")).isFalse();
    }

    /**
     * 租户视图在前缀之内插入租户段；没有租户上下文时写入 global 段，默认视图不受影响。
     */
    @Test
    void shouldScopeKeysByTenantOnlyOnTenantScopedView() {
        RedisJsonOperations scoped = operations.withKeyPrefix(RedisKeyPrefix.of("order-service")).withTenantScope();
        try {
            com.chaos.core.context.RequestContext.setTenantId("t:1");
            assertThat(scoped.redisKey("draft:1"))
                    .isEqualTo(RedisKeyPrefix.of("order-service").apply("t:t%3A1:draft:1"));
            scoped.set("draft:1", new Tenant("t1", "ACTIVE", 1));
            assertThat(scoped.get("draft:1", Tenant.class)).isPresent();

            com.chaos.core.context.RequestContext.setTenantId("t2");
            assertThat(scoped.get("draft:1", Tenant.class)).isEmpty();
        } finally {
            com.chaos.core.context.RequestContext.clear();
        }
        assertThat(scoped.redisKey("draft:1")).isEqualTo(RedisKeyPrefix.of("order-service").apply("global:draft:1"));
        assertThat(operations.redisKey("draft:1")).isEqualTo("draft:1");
    }

    @Test
    void shouldApplyPrefixOnlyOnPrefixedView() {
        RedisJsonOperations prefixed = operations.withKeyPrefix(RedisKeyPrefix.of("order-service"));
        prefixed.set("draft:1", new Tenant("t1", "ACTIVE", 1));

        String fullKey = RedisKeyPrefix.of("order-service").apply("draft:1");
        assertThat(redis).containsKey(fullKey).doesNotContainKey("draft:1");
        assertThat(prefixed.get("draft:1", Tenant.class)).isPresent();
        assertThat(prefixed.multiGet(List.of("draft:1"), Tenant.class)).containsOnlyKeys("draft:1");
        assertThat(operations.get("draft:1", Tenant.class)).isEmpty();
    }

    @Test
    void shouldRejectInvalidArguments() {
        assertThatThrownBy(() -> operations.set("k", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> operations.set(" ", "v")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> operations.set("k", "v", Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }
}
