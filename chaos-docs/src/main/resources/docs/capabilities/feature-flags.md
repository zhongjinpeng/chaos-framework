# 功能开关与灰度

新功能上线时先对部分租户、用户或一定比例的用户开放，观察指标后再全量；出问题时改配置立即关闭，不需要发版回滚。

## 组成（chaos-core，包 `com.chaos.core.feature`）

| 类型 | 说明 |
| --- | --- |
| `FeatureFlags` | `enabled(feature)` 按当前请求的租户、用户判断；`enabled(feature, tenantId, userId)` 用于定时任务、MQ 消费 |
| `FeatureRule` | 规则：`enabled`、`tenants`、`users`、`percentage` |
| `RuleBasedFeatureFlags` | 默认实现，规则来自配置 `chaos.feature.flags` |

## 规则

各条件**同时满足**才开启：

1. `enabled: true`（总开关，默认关闭；未配置的功能也视为关闭）；
2. `tenants` 为空，或当前租户在列表中；
3. `users` 为空，或当前用户在列表中；
4. 按用户（没有用户时按租户）计算的分桶 0–99 小于 `percentage`（默认 100）。

分桶由 `CRC32(功能名 + ":" + 用户)` 计算：同一用户结果固定；比例从 20 调到 60 时，原来开启的用户保持开启。
既没有用户也没有租户时，部分灰度（`percentage < 100`）不开启。

## 使用

```yaml
chaos:
  feature:
    flags:
      new-checkout:
        enabled: true
        tenants: [tenant-a, tenant-b]   # 先对两个租户开放
        percentage: 20                  # 其中 20% 的用户
```

```java
if (featureFlags.enabled("new-checkout")) {
    return newCheckoutService.submit(command);
}
return checkoutService.submit(command);
```

## 动态调整与边界

- 每次判断都读取最新规则。规则放在 Nacos 等配置中心时，配置刷新后（Spring Cloud 重新绑定 `@ConfigurationProperties`）立即生效。
- 开关只决定走哪段代码，不负责数据兼容：新旧逻辑写出的数据必须互相可读，否则关闭开关后旧逻辑无法处理新数据。
- 功能全量后删除开关判断与配置，避免开关越积越多。
- 网关的灰度标签（`X-Gray-Tag`，见 [chaos-gateway](../modules/chaos-gateway.md)）用于把请求路由到灰度实例，与功能开关可以同时使用：
  前者按实例灰度整版代码，后者在同一实例内按用户切换单个功能。
- 规则存放在数据库、需要管理界面时，实现 `FeatureFlags` 并注册为 Bean（实现应缓存规则）。
