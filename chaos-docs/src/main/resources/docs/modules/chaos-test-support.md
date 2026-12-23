# chaos-test-support

## 职责

面向**业务项目**的测试支持库。它解决基于 chaos 写测试时反复出现的几类样板代码：

| 能力 | 类 | 需要的可选依赖 |
| --- | --- | --- |
| 请求 / 租户上下文夹具，作用域结束自动恢复 | `test.context.ChaosTestContext`、`@WithChaosContext`、`ChaosContextExtension` | 无（有 chaos-tenant 时同步 `TenantContext`） |
| 构造 `LoginUser`、写入 Spring Security 上下文 | `test.security.TestLoginUsers`、`ChaosSecurityTestSupport` | chaos-security-api、spring-security-core |
| MockMvc 以指定 LoginUser 发起请求 | `test.security.ChaosMockMvcSecurity` | spring-security-test、spring-test |
| 不连 Redis 的 `RedisTemplate` | `test.redis.InMemoryRedisTemplates` | spring-data-redis |
| Testcontainers 镜像与 `@DynamicPropertySource` 属性注册 | `test.containers.ChaosContainers`、`ChaosTestProperties` | testcontainers（mysql / postgresql 模块按需） |
| 生产安全检查的 `ApplicationContextRunner` 辅助 | `test.boot.ProductionSafetyTestSupport` | spring-boot-test |
| 收集审计事件并断言（限流拒绝、权限拒绝是否留下记录） | `test.audit.CapturingAuditEventPublisher` | chaos-audit |
| DDD 与传统四层架构分层/跨子包边界源码守卫断言 | `test.architecture.DddArchitectureAssertions`、`LayeredArchitectureAssertions` | 无（纯 JDK 源码解析，零外部字节码扫描依赖） |

除 `chaos-core` 与 `junit-jupiter-api` 外，所有依赖都是 optional：项目用到哪个框架，对应辅助类才可用，本模块不会把框架反向带进测试 classpath。

## 引入

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-test-support</artifactId>
    <scope>test</scope>
</dependency>
```

版本由 `chaos-dependencies` 管理。**只能以 test scope 引入**，starter 与库模块不得依赖它（架构测试规则 6、8 校验）。

## 示例

上下文夹具：

```java
@WithChaosContext(tenantId = "tenant-a", userId = "1001")
class OrderApplicationServiceTest {

    @Test
    void shouldCreateOrderForCurrentTenant() {
        assertThat(service.create(command).tenantId()).isEqualTo("tenant-a");
    }

    @Test
    void shouldIsolateTenants() {
        try (ChaosTestContext.Scope ignored = ChaosTestContext.tenant("tenant-b").open()) {
            assertThat(service.list()).isEmpty();
        }
    }
}
```

`RequestContext`、`TenantContext` 是 ThreadLocal，测试里直接 `set` 忘记清理会造成“单跑通过、全量失败”的串号问题；
扩展在每个测试方法结束后一定恢复进入前的上下文。租户/用户 ID 仍经过生产代码的白名单校验。

登录用户：

```java
LoginUser reader = TestLoginUsers.user("1001").tenant("tenant-a").permissions("order:read").build();

mockMvc.perform(get("/api/orders/page").with(ChaosMockMvcSecurity.loginUser(reader)))
       .andExpect(status().isOk());

try (ChaosSecurityTestSupport.Scope ignored = ChaosSecurityTestSupport.withLoginUser(reader)) {
    assertThat(SecurityUtils.hasPermission("order:delete")).isFalse();
}
```

Authentication 的构造方式与生产 JWT 转换器一致：principal 为 `LoginUser`，角色映射为 `ROLE_xxx`，权限编码原样作为 authority。
MockMvc 需要挂载 Spring Security 过滤器链（`@WebMvcTest` 自动挂载；手动构建时 `apply(springSecurity())`）。
若切片测试仅验证 Controller 路由、参数校验、OpenAPI 或响应结构且不需要真实 OAuth2 资源服务器配置，可直接使用 `@ChaosWebMvcTest(controllers = ...)`（`com.chaos.test.web`），它默认关闭安全过滤器链并自动排除 `OAuth2ResourceServerAutoConfiguration` 与 `OAuth2ResourceServerWebSecurityAutoConfiguration`。

集成测试（放在 `src/integration-test/java`，类名 `*IT`，通过 `-Pchaos-integration-test` 运行）：

```java
@Testcontainers
@SpringBootTest
class OrderRepositoryIT {

    @Container
    static final MySQLContainer<?> MYSQL = ChaosContainers.mysql();

    @Container
    static final GenericContainer<?> REDIS = ChaosContainers.redis();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        ChaosContainers.registerDataSource(registry, MYSQL);
        ChaosContainers.registerRedis(registry, REDIS);
    }
}
```

镜像版本在 `ChaosContainers` 中统一固定（`redis:7.4-alpine`、`mysql:8.4`、`postgres:16-alpine`），避免各服务使用 `latest` 导致结果漂移。

生产安全检查：

```java
ProductionSafetyTestSupport.productionMode(contextRunner)
        .run(context -> assertThat(context).hasFailed());
```

审计事件断言：

```java
CapturingAuditEventPublisher publisher = new CapturingAuditEventPublisher();
// ... 触发一次被拒绝的请求
assertThat(publisher.eventsOf("security.permission.denied")).hasSize(1);
```

业务项目架构守卫断言（`chaos create project` 生成的 `ddd` / `layered` / `monolith` 模板已默认预置）：

```java
class ServiceArchitectureTest {

    @Test
    void shouldFollowDddArchitectureAndModuleBoundaries() {
        Path mainJava = Path.of("src/main/java");
        // 校验 DDD 四层包结构、领域层零基础设施依赖（禁 Spring/MyBatis/Servlet）及命名后缀
        DddArchitectureAssertions.assertLayeredArchitecture(mainJava, "com.acme.mall.checkout");
        // 模块化单体/多业务包服务：禁止跨业务包穿透引用兄弟包的 domain/application/infrastructure
        DddArchitectureAssertions.assertModularBoundaries(
                mainJava, "com.acme.mall", List.of("inventory", "promotion", "checkout"));
    }

    @Test
    void shouldFollowLayeredFourTierStructure() {
        Path mainJava = Path.of("src/main/java");
        // 校验传统四层（controller -> service -> mapper -> entity）、全大写 *DTO/*VO 及禁止 Controller 直连 Mapper/Entity
        LayeredArchitectureAssertions.assertFourTierStructure(mainJava, "com.acme.crm.customer");
        // 跨子包调用只允许依赖兄弟包的公开 service 接口（不含 service.impl）与 model.*
        LayeredArchitectureAssertions.assertSiblingModuleBoundaries(
                mainJava.resolve("com/acme/crm/ticket"),
                List.of("com.acme.crm.customer", "com.acme.crm.points"));
    }
}
```

默认入口检查的规则：

| 方法 | 检查内容 |
| --- | --- |
| `DddArchitectureAssertions.assertLayeredArchitecture` | 领域层不依赖 Spring/MyBatis/Servlet/JPA 及本包 `application`/`interfaces`/`infrastructure`；`domain/model` 根下不放类型（按聚合分子包）；`domain/repository` 为继承 `Repository<A, ID>` 的 `*Repository`，不含读查询、分页与 `*Result`/`*DTO`；`domain/event` 为 `*Event`；`application` 不依赖 `infrastructure`/`interfaces`；`application/port` 端口按职责命名（读端口 `*Queries`，禁止 `*Port`/`*Repository`/`*Impl` 后缀）、`port/dto` 为 `*DTO`；`*Result` 字段不使用领域枚举；`interfaces` 与 `persistence/po` 不依赖 `domain`；`persistence/repository/*RepositoryImpl` 与 `persistence/query/*QueriesImpl` 不互相实现对方端口；`interfaces/facade` 只放 `*FacadeImpl`；`@Configuration` 只在 `infrastructure/config`；以及原有的命名后缀、`Controller` 禁止内嵌 `record` 与 `ApplicationService` 禁止非 `private` 嵌套 `record` |
| `DddArchitectureAssertions.assertModularBoundaries` | 业务包之间不 import 对方 `application`/`domain`/`infrastructure` |
| `LayeredArchitectureAssertions.assertFourTierStructure` | 各目录后缀（含 `model/query` 的 `*Query`）、Controller 不依赖 Mapper/Entity、`@Configuration` 只在本业务包 `config` |
| `LayeredArchitectureAssertions.assertSiblingModuleBoundaries` | 兄弟业务包只依赖 `service` 接口与 `model.*` |

按需（opt-in）规则，更严格，新服务建议全部启用（2.0.0 起）：

```java
// DDD：业务包之间只经 facade；facade 不暴露内部类型；*FacadeImpl 在 interfaces/facade
DddArchitectureAssertions.assertCrossModuleAccessOnlyViaFacade(mainJava, "com.acme.mall", List.of("inventory", "checkout"));
// DDD（4.4.0+）：shared 不依赖业务包、业务包不依赖根 config；每个业务包四层完整；不使用 Spring JDBC
DddArchitectureAssertions.assertRootPackagesDoNotCoupleModules(mainJava, "com.acme.mall", List.of("inventory", "checkout"));
DddArchitectureAssertions.assertModulesHaveFourLayers(mainJava, "com.acme.mall", List.of("inventory", "checkout"));
MapperSqlConventions.assertNoJdbcAccess(mainJava);
// DDD：外部 *-api 类型只出现在 infrastructure/client、infrastructure/config、interfaces/messaging
DddArchitectureAssertions.assertExternalApiConfinedToAdapters(mainJava, "com.acme.mall.checkout", List.of("com.acme.order.api"));
// DDD：infrastructure/client 下禁止 @Primary，按配置属性 + @ConditionalOnProperty 选择实现
DddArchitectureAssertions.assertRemoteAdaptersSelectedByProperty(mainJava, "com.acme.mall.checkout");
// DDD（4.3.0+）：严格包收口、应用服务单构造器/禁返领域模型/协作者字段命名对齐
DddArchitectureAssertions.assertStrictPackageConventions(mainJava, "com.acme.mall");
DddArchitectureAssertions.assertApplicationServicesHaveSingleConstructor(mainJava, "com.acme.mall");
DddArchitectureAssertions.assertApplicationServicesDoNotReturnDomainModels(mainJava, "com.acme.mall");
DddArchitectureAssertions.assertCollaboratorFieldsMatchTypeName(mainJava, "com.acme.mall");
// DDD（4.3.0+）：端口仅在 infrastructure（非 Mapper）实现、写端口禁收 *Result（仅校验入参，纯界面读查询仍须放 *Queries 而非 *Store/*Log）、契约禁反依赖 service、service 辅助类须包私有、Result 禁暴露 domain.model.*
DddArchitectureAssertions.assertApplicationPortsImplementedOnlyInInfrastructure(mainJava, "com.acme.mall");
DddArchitectureAssertions.assertWritePortsDoNotAcceptApplicationResults(mainJava, "com.acme.mall");
DddArchitectureAssertions.assertApplicationContractsDoNotDependOnServices(mainJava, "com.acme.mall");
DddArchitectureAssertions.assertApplicationServiceHelpersArePackagePrivate(mainJava, "com.acme.mall");
DddArchitectureAssertions.assertResultsDoNotExposeDomainModels(mainJava, "com.acme.mall");
// LAYERED：外部 *-api 类型只出现在 client 子包（impl、dto 等）、config、listener
LayeredArchitectureAssertions.assertExternalApiConfinedToClientImplementations(
        mainJava, "com.acme.crm.ticket", List.of("com.acme.order.api"));
// LAYERED：client 下禁止 @Primary
LayeredArchitectureAssertions.assertRemoteClientsSelectedByProperty(mainJava, "com.acme.crm.ticket");
```

规则含义与理由见 [业务服务架构规范](../standards/service-architecture-standards.md)。

## 注意事项

- `InMemoryRedisTemplates` 只模拟 `opsForValue().set/get` 与 `delete`；需要 Lua、过期、Hash 等真实语义时使用 Redis 容器。
- `@WithChaosContext` 只作用于执行测试方法的线程，测试内自建线程池需要走框架的上下文传播。
- 框架仓库内部的 `chaos-autoconfigure`、`chaos-security`、`chaos-authorization`、`chaos-gateway`、`chaos-security-redis` 测试同样使用本模块（test scope）：辅助类只允许有一份，不允许各测试各抄一遍。
