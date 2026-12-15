# chaos-autoconfigure

## 职责

全部 chaos 功能的 Spring Boot 自动装配集中在这一个模块（参照 `spring-boot-autoconfigure` 的组织方式），共登记 **30 个**顶层 `@AutoConfiguration` 类：

| 包 | 自动装配类（共 30 个） |
| --- | --- |
| `com.chaos.autoconfigure.web` | `ChaosWebAutoConfiguration` |
| `...web.reactive` | `ChaosWebReactiveAutoConfiguration` |
| `...service` | `ChaosServiceAutoConfiguration`、`ChaosFileTaskAutoConfiguration`、`ChaosNotificationAutoConfiguration` |
| `...tenant` | `ChaosTenantAutoConfiguration` |
| `...audit` / `...audit.jdbc` | `ChaosAuditAutoConfiguration`、`ChaosAuditJdbcAutoConfiguration` |
| `...security` / `...security.redis` | `ChaosSecurityAutoConfiguration`、`ChaosSecurityRedisAutoConfiguration` |
| `...authorization` | `ChaosAuthorizationAutoConfiguration` |
| `...gateway` / `...gateway.nacos` | `ChaosGatewayAutoConfiguration`、`ChaosGatewayNacosAutoConfiguration` |
| `...cloud` / `...cloud.loadbalancer` / `...cloud.nacos` | `ChaosCloudAutoConfiguration`、`ChaosLoadBalancerAutoConfiguration`、`ChaosCloudNacosAutoConfiguration` |
| `...excel` | `ChaosExcelAutoConfiguration` |
| `...feature` | `ChaosFeatureAutoConfiguration` |
| `...job` | `ChaosJobAutoConfiguration` |
| `...metrics` | `ChaosMetricsAutoConfiguration` |
| `...mq` | `ChaosMqAutoConfiguration`、`ChaosMqOutboxAutoConfiguration` |
| `...mybatis` | `ChaosMybatisAutoConfiguration` |
| `...number` | `ChaosNumberAutoConfiguration` |
| `...process` | `ChaosProcessAutoConfiguration` |
| `...redis` | `ChaosRedisAutoConfiguration`、`ChaosRedisCacheAsideAutoConfiguration` |
| `...storage` | `ChaosStorageAutoConfiguration` |
| `...time` | `ChaosTimeAutoConfiguration` |
| `...diagnostics` | `ChaosDiagnosticsAutoConfiguration` |
| `...support` | 生产安全与后台周期任务支撑：`ProductionSafety`、`ProductionSafetyEnforcer`、`@UnsafeForProduction`、`PeriodicTaskLifecycle`（统一托管 Saga 恢复、流程超时扫描、文件任务回收、审计保留期清理等 `PeriodicTask`，存在 `DistributedLock` 时保证单实例执行） |

所有自动装配登记在唯一的 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`。

## 依赖方式

业务应用通过 `chaos-*-starter` 间接引入，不直接依赖本模块；库模块不得依赖本模块。

本模块把所有 chaos 功能库与三方框架声明为 `optional`，由 starter 决定真正引入哪些：

- 每个自动装配以类级 `@ConditionalOnClass` 声明其功能库（如 `com.chaos.web.config.ChaosWebProperties`）与框架；
- 引用可选类型的 `@Bean` 放入带 `@ConditionalOnClass` 的嵌套配置类，或像授权服务器的 Redis/JDBC 存储那样，
  把引用可选类型的代码集中到只在类存在时才调用的辅助类（`AuthorizationRedisStores`、`AuthorizationJdbcStores`）；
- `@Bean` 方法签名（包括 `ObjectProvider<可选类型>` 泛型参数）会被 Spring 反射解析，不能直接出现可选类型；
- Servlet / 响应式专属装配分别声明 `@ConditionalOnWebApplication(SERVLET / REACTIVE)`（例如网关的 `@EnableWebFluxSecurity`
  在 Servlet 应用中会与 Servlet 安全配置冲突）。

`OptionalDependencyIsolationTest` 用隔离的 `URLClassLoader` 物理移除一组 jar（逐个三方依赖族、逐个 chaos 功能库、全部功能库），
在 none / servlet / reactive 三种应用类型下按真实应用方式导入全部自动装配并刷新上下文，防止出现 `NoClassDefFoundError`。
新增自动装配或可选依赖时必须保持该测试通过。

## 配置

```yaml
chaos:
  production-safety:
    enabled: true
    # 未设置时按 profiles 判断
    production-mode:
    profiles: prod,production,prd
    # 默认 true：发现危险默认实现时阻断启动；false 时只输出 WARN
    fail-fast: true
    # 迁移期逃生开关
    allow-unsafe-defaults: false
```

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 总开关 |
| `production-mode` | 空 | 显式声明生产模式；为空时按 `profiles` 判断 |
| `profiles` | `prod,production,prd` | 视为生产的 profile。K8s 等不设置 profile 的部署请显式配置 `production-mode=true` |
| `fail-fast` | `true` | 默认阻断启动（`false` 时降级为 WARN 日志） |
| `allow-unsafe-defaults` | `false` | 迁移期临时放行 |

## 行为

生产模式下检测到以下危险兜底实现时，默认抛出异常阻断启动：

- chaos-web / chaos-web-reactive：`InMemoryRateLimiter`、`InMemoryIdempotentRepository`、`InMemoryIdempotentResponseStore`、`InMemoryPushTicketStore`
- chaos-security / chaos-gateway：`NoopJwtRevocationService`、网关未限定 `issuer-uri`/`audiences`
- chaos-tenant：`NoopTenantStatusProvider`
- chaos-mybatis / chaos-process / chaos-storage / chaos-number：`NoopDataScopeProvider`、`InMemoryProcessStore`、`LocalObjectStorageClient`、`InMemorySequenceStore`
- 其他模块通过 `@UnsafeForProduction` 或 `ProductionSafety.checkUnsafeDefaultBeans` 声明的实现

直接阻断启动可避免服务带着单机内存限流、空操作撤销或本地临时存储静默上线。

## 扩展点

```java
@Bean
@ConditionalOnMissingBean
@UnsafeForProduction(value = InMemoryFooRepository.class, message = "chaos-foo: 生产环境不能使用 InMemoryFooRepository")
public FooRepository fooRepository() {
    return new InMemoryFooRepository();
}

@Bean
public SmartInitializingSingleton chaosFooProductionSafetyChecker(Environment environment,
                                                                  ConfigurableListableBeanFactory beanFactory) {
    return new ProductionSafetyEnforcer(environment, beanFactory);
}
```

不使用注解时可调用 `ProductionSafety.checkUnsafeDefaultBeans(environment, beanFactory, Map.of(类名, 提示))`。
`warnUnsafeDefaultBeans` 为历史方法名，行为与 `checkUnsafeDefaultBeans` 相同（同样遵循 `fail-fast`）。

## 注意事项

- `ProductionSafetyEnforcer` 会把 CGLIB 代理的配置类还原为用户类后再扫描 `@Bean` 方法，`@Configuration` 默认的
  `proxyBeanMethods=true` 不会再导致漏检。
- 生产环境如果仍依赖内存/Noop 实现，启动会直接失败；上线前请先引入 `chaos-redis-starter` 等生产基础设施实现，仅在迁移期临时开启 `allow-unsafe-defaults`。
