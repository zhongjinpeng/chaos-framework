package com.chaos.tenant.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantStatus;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.RedisConnectionFailureException;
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
    void cachesDescriptorButNotRedisFailures() {
        when(values.get("iam:tenant:descriptor:t_acme"))
                .thenThrow(new RedisConnectionFailureException("down"))
                .thenReturn("{\"status\":\"ACTIVE\"}");

        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.UNKNOWN);
        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(provider.get("t_acme").status()).isEqualTo(TenantStatus.ACTIVE);
        verify(values, times(2)).get(anyString());
    }
}
