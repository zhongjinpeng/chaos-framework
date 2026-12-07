package com.chaos.redis.key;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContext;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link TenantAwareCacheKeyStrategy} 单元测试。
 */
class TenantAwareCacheKeyStrategyTest {

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void shouldScopeByTenantWhenPresentAndFallbackToGlobalWhenAbsentOrWhitelisted() {
        TenantAwareCacheKeyStrategy strategy = new TenantAwareCacheKeyStrategy(
                RedisKeyPrefix.of("order-service"),
                Set.of("sys_dict", " region "));

        assertThat(strategy.isGlobalNamespace("sys_dict")).isTrue();
        assertThat(strategy.isGlobalNamespace("region")).isTrue();
        assertThat(strategy.isGlobalNamespace("orders")).isFalse();
        assertThat(strategy.isGlobalNamespace(" ")).isFalse();

        // 无租户上下文时归入 global 作用域
        assertThat(strategy.build("orders", "1001")).isEqualTo("order-service:global:orders:1001");

        // 存在租户上下文且非全局缓存名时拼装 <appPrefix>:t:<tenantId>:<namespace>:<key>
        RequestContext.setTenantId("tenant-a");
        assertThat(strategy.build("orders", "1001")).isEqualTo("order-service:t:tenant-a:orders:1001");

        // 切换租户后相同业务 key 自动隔离
        RequestContext.setTenantId("tenant-b");
        assertThat(strategy.build("orders", "1001")).isEqualTo("order-service:t:tenant-b:orders:1001");

        // 命中全局共享白名单的命名空间不区分租户
        assertThat(strategy.build("sys_dict", "gender")).isEqualTo("order-service:global:sys_dict:gender");
    }

    @Test
    void shouldSupportEmptyPrefixAndBlankNamespace() {
        TenantAwareCacheKeyStrategy defaultStrategy = new TenantAwareCacheKeyStrategy();
        assertThat(defaultStrategy.build(null, "k1")).isEqualTo("global:k1");

        RequestContext.setTenantId("t1");
        assertThat(defaultStrategy.build("", "k1")).isEqualTo("t:t1:k1");
    }
}
