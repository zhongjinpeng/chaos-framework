package com.chaos.security.redis.signature;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.security.api.signature.ApiCredential;
import com.chaos.security.api.signature.StaticApiCredentialProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * {@link RedisApiCredentialProvider} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisApiCredentialProviderTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldSaveFindDeleteFallbackAndRejectSpoofedAppKeys() {
        Map<String, String> store = new HashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(org.mockito.ArgumentMatchers.anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        org.mockito.Mockito.doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
        when(redisTemplate.delete(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> store.remove(inv.getArgument(0)) != null);

        StaticApiCredentialProvider fallback = new StaticApiCredentialProvider(List.of(
                new ApiCredential("static-partner", "static-secret", "tenant-static", Set.of("order:read"), true)));
        RedisApiCredentialProvider provider = new RedisApiCredentialProvider(
                redisTemplate, "chaos:test:cred:", new ObjectMapper(), fallback);

        ApiCredential dynamic = new ApiCredential("partner-1", "dyn-secret", "tenant-a", Set.of("order:write"), true);
        provider.save(dynamic);
        assertThat(provider.find("partner-1")).contains(dynamic);
        assertThat(provider.find("static-partner")).isPresent();

        provider.delete("partner-1");
        assertThat(provider.find("partner-1")).isEmpty();

        // 非法或包含冒号注入字符的 appKey 一律拒绝
        assertThat(provider.find("partner:injected")).isEmpty();
        assertThatThrownBy(() -> provider.save(new ApiCredential("bad:key", "s", null, Set.of(), true)))
                .isInstanceOf(IllegalArgumentException.class);

        // JSON 中 appKey 与查询键不一致时拒绝加载
        store.put("chaos:test:cred:partner-2", "{\"appKey\":\"other\",\"secret\":\"s\",\"enabled\":true}");
        assertThat(provider.find("partner-2")).isEmpty();
    }

    /**
     * 在 Redis 中吊销/删除的 AppKey 不得被同名静态配置兜底"复活"；只有 purge 后才恢复静态兜底。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldNotReviveRevokedAppKeyFromStaticFallback() {
        Map<String, String> store = new HashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(org.mockito.ArgumentMatchers.anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        org.mockito.Mockito.doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
        when(redisTemplate.delete(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> store.remove(inv.getArgument(0)) != null);
        StaticApiCredentialProvider fallback = new StaticApiCredentialProvider(List.of(
                new ApiCredential("static-partner", "static-secret", "tenant-static", Set.of("order:read"), true)));
        RedisApiCredentialProvider provider = new RedisApiCredentialProvider(
                redisTemplate, "chaos:test:cred:", new ObjectMapper(), fallback);

        provider.save(new ApiCredential("static-partner", "rotated", "tenant-static", Set.of(), true));
        provider.delete("static-partner");
        assertThat(provider.find("static-partner")).isEmpty();

        provider.purge("static-partner");
        assertThat(provider.find("static-partner")).map(ApiCredential::secret).contains("static-secret");

        provider.revoke("static-partner");
        assertThat(provider.find("static-partner")).isEmpty();
        assertThat(store.get("chaos:test:cred:static-partner")).contains("\"revoked\":true");

        // 运维直接写入的墓碑同样生效
        store.put("chaos:test:cred:static-partner", "{\"appKey\":\"static-partner\",\"revoked\":true}");
        assertThat(provider.find("static-partner")).isEmpty();
    }
}
