package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.authorization.mfa.MfaChallenge;
import com.chaos.security.api.auth.LoginUser;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 序列化往返与 key 规范化；脚本语义由 {@code RedisAuthorizationStoresIT} 在真实 Redis 上验证。
 */
class RedisMfaChallengeStoreTest {

    @Test
    void challengeShouldSurviveSerialization() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        RedisMfaChallengeStore store = new RedisMfaChallengeStore(template, "mfa::");
        MfaChallenge challenge = new MfaChallenge("id", new LoginUser("1", "alice", "t1", Set.of("r"), Set.of("p")),
                "web", "password", Instant.parse("2026-12-21T00:00:00.123Z"));

        store.save(challenge, Duration.ofSeconds(2));
        ArgumentCaptor<Object> arguments = ArgumentCaptor.forClass(Object.class);
        verify(template).execute(any(RedisScript.class), eq(List.of("mfa:challenge:id")), arguments.capture(),
                arguments.capture());
        assertThat(arguments.getAllValues().get(1)).isEqualTo("2000");

        when(template.execute(any(RedisScript.class), eq(List.of("mfa:challenge:id")), eq("5")))
                .thenReturn(arguments.getAllValues().getFirst());
        assertThat(store.attempt("id", 5)).contains(challenge);
        assertThat(store.attempt("missing", 5)).isEmpty();
    }
}
