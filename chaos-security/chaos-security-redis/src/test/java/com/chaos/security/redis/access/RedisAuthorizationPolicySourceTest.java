package com.chaos.security.redis.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.access.AccessEffect;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.api.access.AttributeOperator;
import com.chaos.security.api.access.AuthorizationPolicy;
import com.chaos.security.api.access.AuthorizationRequest;
import com.chaos.security.api.access.AuthorizationResource;
import com.chaos.security.api.access.ConditionDefinition;
import com.chaos.security.api.access.PolicyDefinition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * Redis 策略来源测试。
 */
class RedisAuthorizationPolicySourceTest {

    private static final String DENY_EXTERNAL = """
            [{"id": "deny-external", "effect": "DENY", "actions": ["order:read"],
              "conditions": [{"left": "environment.network", "operator": "EQ", "values": ["external"]}]}]
            """;

    /**
     * Redis 中的 JSON 策略应转换为可执行策略。
     */
    @Test
    void shouldLoadPoliciesFromRedis() {
        String json = """
                [
                  {
                    "id": "deny-external",
                    "effect": "DENY",
                    "actions": ["order:read"],
                    "conditions": [
                      {"left": "environment.network", "operator": "EQ", "values": ["external"]}
                    ]
                  }
                ]
                """;
        RedisAuthorizationPolicySource source = new RedisAuthorizationPolicySource(template(json), null, null);

        List<AuthorizationPolicy> policies = source.policies();

        assertThat(source.key()).isEqualTo(RedisAuthorizationPolicySource.DEFAULT_KEY);
        assertThat(policies).hasSize(1);
        assertThat(policies.getFirst().decide(AuthorizationRequest.of(
                AccessSubject.ANONYMOUS,
                "order:read",
                AuthorizationResource.NONE,
                Map.of("network", "external"))).effect()).isEqualTo(AccessEffect.DENY);
    }

    /**
     * key 不存在或为空时返回空策略列表，而不是报错。
     */
    @Test
    void shouldReturnEmptyWhenKeyIsMissing() {
        assertThat(new RedisAuthorizationPolicySource(template(null)).policies()).isEmpty();
        assertThat(new RedisAuthorizationPolicySource(template("  ")).policies()).isEmpty();
    }

    /**
     * 曾加载过策略后 key 被淘汰或误删，不能静默变成空策略（会放行所有 DENY 规则），应沿用最后一次加载的策略。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldKeepLastKnownGoodPoliciesWhenKeyDisappears() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(operations);
        when(operations.get(anyString())).thenReturn(DENY_EXTERNAL, null, "  ", "[]", null);
        RedisAuthorizationPolicySource source = new RedisAuthorizationPolicySource(template);

        assertThat(source.policies()).hasSize(1);
        assertThat(source.isServingLastKnownGood()).isFalse();

        assertThat(source.policies()).hasSize(1);
        assertThat(source.policies()).hasSize(1);
        assertThat(source.isServingLastKnownGood()).isTrue();
        assertThat(source.missingKeyCount()).isEqualTo(2);

        assertThat(source.policies()).as("显式写入 [] 才清空策略").isEmpty();
        assertThat(source.isServingLastKnownGood()).isFalse();
        assertThat(source.policies()).as("清空后的 last-known-good 是空列表").isEmpty();
    }

    /**
     * Redis 访问失败必须向上抛出（fail-closed），不能当成空策略。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldPropagateRedisFailure() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(operations);
        when(operations.get(anyString())).thenThrow(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> new RedisAuthorizationPolicySource(template).policies())
                .hasMessage("redis down");
    }

    /**
     * 策略写错时的诊断要指出是哪个 Redis key，否则运维只能盲猜。
     */
    @Test
    void shouldReportRedisKeyInDiagnostics() {
        RedisAuthorizationPolicySource source = new RedisAuthorizationPolicySource(
                template("[{\"id\":\"bad\",\"actions\":[\"order:read\"],\"conditions\":[{\"left\":\"subject.userId\","
                        + "\"operator\":\"IN\"}]}]"),
                "chaos:test:policies",
                null);

        assertThatThrownBy(source::policies)
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("缺少比较值")
                .hasMessageContaining("Redis key chaos:test:policies 中的策略[0]");
    }

    /**
     * JSON 本身非法时同样给出带 key 的诊断。
     */
    @Test
    void shouldReportInvalidJson() {
        RedisAuthorizationPolicySource source =
                new RedisAuthorizationPolicySource(template("not-json"), "chaos:test:policies", null);

        assertThatThrownBy(source::policies)
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("Redis key chaos:test:policies");
    }

    /**
     * 升级后更严格的校验拒绝了 Redis 中的历史策略（例如 BETWEEN 上下界颠倒）：沿用 last-known-good，而不是拒绝所有请求。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldKeepLastKnownGoodWhenPoliciesBecomeInvalid() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(operations);
        when(operations.get(anyString())).thenReturn(DENY_EXTERNAL, REVERSED_BETWEEN, DENY_EXTERNAL);
        RedisAuthorizationPolicySource source = new RedisAuthorizationPolicySource(template);

        assertThat(source.policies()).hasSize(1);
        assertThat(source.policies()).extracting(AuthorizationPolicy::id).containsExactly("deny-external");
        assertThat(source.isServingLastKnownGood()).isTrue();
        assertThat(source.invalidPolicyCount()).isEqualTo(1);

        assertThat(source.policies()).hasSize(1);
        assertThat(source.isServingLastKnownGood()).isFalse();
    }

    /**
     * 重启后从未加载过且 Redis 中策略非法：有本地快照时从快照恢复，没有快照时 fail-closed 抛出。
     */
    @Test
    void shouldRestoreSnapshotWhenPoliciesInvalidAfterRestart(@TempDir Path tempDir) throws Exception {
        Path snapshot = tempDir.resolve("policies.json");
        Files.writeString(snapshot, DENY_EXTERNAL);

        RedisAuthorizationPolicySource restarted =
                new RedisAuthorizationPolicySource(template(REVERSED_BETWEEN), null, null, snapshot);
        assertThat(restarted.policies()).extracting(AuthorizationPolicy::id).containsExactly("deny-external");
        assertThat(restarted.isServingLastKnownGood()).isTrue();
        assertThat(Files.readString(snapshot)).as("非法策略不能覆盖快照").isEqualTo(DENY_EXTERNAL);

        RedisAuthorizationPolicySource withoutFallback =
                new RedisAuthorizationPolicySource(template(REVERSED_BETWEEN), null, null, null);
        assertThatThrownBy(withoutFallback::policies).hasMessageContaining("reversed-amount");
        assertThat(withoutFallback.invalidPolicyCount()).isEqualTo(1);
    }

    private static final String REVERSED_BETWEEN = """
            [{"id": "reversed-amount", "effect": "DENY", "actions": ["order:read"],
              "conditions": [{"left": "resource.amount", "operator": "BETWEEN", "values": ["500", "100"]}]}]
            """;

    /**
     * save 便于运维脚本与测试把策略写回 Redis。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldSavePoliciesAsJson() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(operations);
        RedisAuthorizationPolicySource source =
                new RedisAuthorizationPolicySource(template, "chaos:test:policies", null);

        source.save(List.of(PolicyDefinition.deny(
                "deny-external",
                Set.of("order:read"),
                List.of(ConditionDefinition.of("environment.network", AttributeOperator.EQ, Set.of("external"))))));

        verify(operations).set(
                org.mockito.ArgumentMatchers.eq("chaos:test:policies"),
                org.mockito.ArgumentMatchers.contains("deny-external"));
    }

    /**
     * 配置本地快照后：成功加载即原子写入快照；新实例（重启）在 key 缺失时从快照恢复，而不是退化为空策略。
     */
    @Test
    void shouldRestoreLastKnownGoodFromSnapshotAfterRestart(@TempDir Path tempDir) throws Exception {
        Path snapshot = tempDir.resolve("nested/policies.json");
        RedisAuthorizationPolicySource first =
                new RedisAuthorizationPolicySource(template(DENY_EXTERNAL), null, null, snapshot);
        assertThat(first.policies()).hasSize(1);
        assertThat(Files.readString(snapshot)).isEqualTo(DENY_EXTERNAL);
        assertThat(first.snapshotPath()).isEqualTo(snapshot);

        // 模拟重启：新实例从未读到过 key，key 已被淘汰
        RedisAuthorizationPolicySource restarted =
                new RedisAuthorizationPolicySource(template(null), null, null, snapshot);
        List<AuthorizationPolicy> restored = restarted.policies();
        assertThat(restored).hasSize(1);
        assertThat(restored.getFirst().decide(AuthorizationRequest.of(
                AccessSubject.ANONYMOUS,
                "order:read",
                AuthorizationResource.NONE,
                Map.of("network", "external"))).effect()).isEqualTo(AccessEffect.DENY);
        assertThat(restarted.isServingLastKnownGood()).isTrue();

        // 未配置快照时保持原行为：重启后 key 缺失按空策略处理
        assertThat(new RedisAuthorizationPolicySource(template(null), null, null, null).policies()).isEmpty();
        // 快照文件不存在时同样按空策略处理
        assertThat(new RedisAuthorizationPolicySource(template(null), null, null, tempDir.resolve("absent.json"))
                .policies()).isEmpty();

        // 快照损坏时 fail-closed 抛出，而不是静默放行
        Files.writeString(snapshot, "not-json");
        assertThatThrownBy(() -> new RedisAuthorizationPolicySource(template(null), null, null, snapshot).policies())
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("本地快照");

        // 显式写入 [] 也会落盘，重启后恢复为空策略
        new RedisAuthorizationPolicySource(template("[]"), null, null, snapshot).policies();
        assertThat(Files.readString(snapshot)).isEqualTo("[]");
        try (var files = Files.list(snapshot.getParent())) {
            assertThat(files.map(path -> path.getFileName().toString())).containsExactly("policies.json");
        }
    }

    @SuppressWarnings("unchecked")
    private StringRedisTemplate template(String json) {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(operations);
        when(operations.get(anyString())).thenReturn(json);
        return template;
    }
}
