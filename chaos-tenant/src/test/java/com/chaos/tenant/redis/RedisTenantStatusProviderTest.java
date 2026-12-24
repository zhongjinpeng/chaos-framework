package com.chaos.tenant.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusUnavailableException;
import com.chaos.tenant.access.PlanTenantAccessAuthorizer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * 租户状态的解析、缓存与故障处理。
 */
class RedisTenantStatusProviderTest {

    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);

    private final RedisTenantStatusProvider provider = new RedisTenantStatusProvider(redisTemplate,
            "iam:tenant:descriptor:", Duration.ofSeconds(30), 100);

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(values);
    }

    @Test
    void parsesPublishedDescriptor() {
        TenantDescriptor descriptor = RedisTenantStatusProvider.parse("t_acme",
                "{\"tenantId\":\"t_acme\",\"status\":\"FROZEN\",\"isolationMode\":\"SHARED_SCHEMA\",\"extra\":1}");

        assertThat(descriptor.tenantId()).isEqualTo("t_acme");
        assertThat(descriptor.status()).isEqualTo(TenantStatus.FROZEN);
        assertThat(descriptor.isolationMode()).isEqualTo(TenantIsolationMode.SHARED_SCHEMA);
    }

    /** 内嵌对象里的 status 不能被当成租户状态，格式错误一律按未知处理。 */
    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "[]", "{\"status\":\"SOMETHING\"}", "{\"status\":1}",
            "{\"plan\":{\"status\":\"ACTIVE\"}}"})
    void unrecognizedContentIsUnknown(String json) {
        assertThat(RedisTenantStatusProvider.parse("t_acme", json).status()).isEqualTo(TenantStatus.UNKNOWN);
    }

    @Test
    void redisFailureWithoutLastKnownValueIsUnavailableAndNotCached() {
        when(values.get("iam:tenant:descriptor:t_acme"))
                .thenThrow(new RedisConnectionFailureException("down"))
                .thenReturn("{\"status\":\"ACTIVE\"}");

        assertThatThrownBy(() -> provider.get("t_acme")).isInstanceOf(TenantStatusUnavailableException.class);
        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.ACTIVE);
        verify(values, times(2)).get(anyString());
    }

    /** Redis 抖动时沿用最近一次已知状态，不让全平台请求被拒绝。 */
    @Test
    void redisFailureServesLastKnownStatus() {
        when(values.get("iam:tenant:descriptor:t_acme"))
                .thenReturn("{\"status\":\"FROZEN\"}")
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.FROZEN);
        // 清掉一级缓存但保留沿用值，模拟 cache-ttl 到期后 Redis 故障。
        RedisTenantStatusProvider noStale = new RedisTenantStatusProvider(redisTemplate,
                "iam:tenant:descriptor:", Duration.ofNanos(1), 100, Duration.ofMinutes(10));
        when(values.get("iam:tenant:descriptor:t_other"))
                .thenReturn("{\"status\":\"ACTIVE\"}")
                .thenThrow(new RedisConnectionFailureException("down"));
        assertThat(noStale.get("t_other").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(noStale.get("t_other").status()).isEqualTo(TenantStatus.ACTIVE);
    }

    /** 关闭沿用后，故障一律报不可用。 */
    @Test
    void staleIfErrorCanBeDisabled() {
        RedisTenantStatusProvider strict = new RedisTenantStatusProvider(redisTemplate,
                "iam:tenant:descriptor:", Duration.ofNanos(1), 100, Duration.ZERO);
        when(values.get("iam:tenant:descriptor:t_acme"))
                .thenReturn("{\"status\":\"ACTIVE\"}")
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThat(strict.get("t_acme").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThatThrownBy(() -> strict.get("t_acme")).isInstanceOf(TenantStatusUnavailableException.class);
    }

    /** 畸形租户 ID 不访问 Redis，也不抛异常。 */
    @Test
    void malformedTenantIdIsUnknownWithoutTouchingRedis() {
        TenantDescriptor descriptor = provider.get("bad id\n' or 1=1");

        assertThat(descriptor.status()).isEqualTo(TenantStatus.UNKNOWN);
        assertThat(descriptor.tenantId()).isEmpty();
        verify(values, times(0)).get(anyString());
    }

    @Test
    void parsesPlanWithExpiryQuotasAndFeatures() {
        TenantDescriptor descriptor = RedisTenantStatusProvider.parse("t_acme",
                "{\"status\":\"ACTIVE\",\"plan\":{\"code\":\"pro\",\"name\":\"专业版\","
                        + "\"expiresAt\":\"2999-01-01T00:00:00Z\",\"quotas\":{\"users\":200,\"export\":0},"
                        + "\"features\":[\"report\",\"export\"]}}");

        assertThat(descriptor.plan().code()).isEqualTo("pro");
        assertThat(descriptor.plan().name()).isEqualTo("专业版");
        assertThat(descriptor.plan().expiresAt()).isEqualTo(Instant.parse("2999-01-01T00:00:00Z"));
        // 显式配额优先于 features 简写。
        assertThat(descriptor.plan().quotas()).containsEntry("users", 200L).containsEntry("report", 1L)
                .containsEntry("export", 0L);
        assertThat(descriptor.accessible()).isTrue();
        assertThat(new PlanTenantAccessAuthorizer(id -> descriptor).isAllowed("feature:report", "t_acme")).isTrue();
        assertThat(new PlanTenantAccessAuthorizer(id -> descriptor).isAllowed("feature:export", "t_acme")).isFalse();
    }

    @Test
    void expiredOrUnreadablePlanExpiryMakesTenantInaccessible() {
        assertThat(RedisTenantStatusProvider.parse("t_acme",
                "{\"status\":\"ACTIVE\",\"plan\":{\"expiresAt\":1000}}").accessible()).isFalse();
        assertThat(RedisTenantStatusProvider.parse("t_acme",
                "{\"status\":\"ACTIVE\",\"plan\":{\"expiresAt\":\"next year\"}}").accessible()).isFalse();
        assertThat(RedisTenantStatusProvider.parse("t_acme", "{\"status\":\"ACTIVE\"}").accessible()).isTrue();
    }

    /** 失效通知让停用立即生效，不必等本地缓存过期。 */
    @Test
    void invalidationMessageEvictsLocalCache() {
        when(values.get("iam:tenant:descriptor:t_acme"))
                .thenReturn("{\"status\":\"ACTIVE\"}")
                .thenReturn("{\"status\":\"DISABLED\"}")
                .thenReturn("{\"status\":\"ACTIVE\"}");

        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.ACTIVE);
        provider.onMessage(new DefaultMessage("ch".getBytes(StandardCharsets.UTF_8),
                "t_acme".getBytes(StandardCharsets.UTF_8)), null);
        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.DISABLED);
        provider.onMessage(new DefaultMessage("ch".getBytes(StandardCharsets.UTF_8),
                "*".getBytes(StandardCharsets.UTF_8)), null);
        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.ACTIVE);
    }

    @Test
    void publishInvalidationSendsTenantIdToChannel() {
        RedisTenantStatusProvider.publishInvalidation(redisTemplate,
                RedisTenantStatusProvider.DEFAULT_INVALIDATION_CHANNEL, " t_acme ");
        RedisTenantStatusProvider.publishInvalidation(redisTemplate, " ", "t_acme");

        verify(redisTemplate, times(1)).convertAndSend("chaos:tenant:status:invalidate", "t_acme");
    }
}
