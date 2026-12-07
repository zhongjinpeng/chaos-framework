# 测试与 CI

本文说明框架仓库的测试分层、CI 流水线与各验证脚本。业务项目的测试要求见 [开发规范第 13 节](standards/development-standards.md#13-测试)。

## 1. 测试分层

| 层级 | 位置与命名 | 运行方式 | 说明 |
| --- | --- | --- | --- |
| 单元测试 | `src/test/java`，`*Test` | `./mvnw -B test` | 不启动外部依赖；包含架构测试 |
| 架构测试 | `chaos-architecture-tests`；`chaos-autoconfigure` 的 `ArchitectureRulesArchUnitTest` | 随单元测试执行 | 依赖方向、模块边界、BOM 登记、注释规范 |
| 可选依赖隔离 | `chaos-autoconfigure` 的 `OptionalDependencyIsolationTest` | 本地随单元测试执行；CI 中为独立的 `isolation` 作业 | 逐个移除可选 jar 并启动全部自动装配，见下文 |
| 集成测试 | `src/integration-test/java`，`*IT` | `-Pchaos-integration-test verify` | Testcontainers 真实中间件，需要 Docker |
| 生成工程验证 | `scripts/verify-generated-projects.sh` | 手动 / CI | archetype 与 CLI 模板生成后 `mvn verify` |
| 示例链路冒烟 | `scripts/smoke-examples-jwt.sh` | 手动 / CI（仅主干） | 授权服务器 → 网关 → 订单服务 |

本地复现 CI 时，Maven 命令追加 `-s .mvn/settings-central.xml -gs .mvn/settings-central.xml`。

### 可选依赖隔离测试的耗时

`OptionalDependencyIsolationTest` 为 85 个场景各启动一个 `-Xmx512m` 的子 JVM，单独运行约 8～9 分钟。CI 把它拆到与 `build` 并行的 `isolation` 作业，主流水线不再等待它。
`.mvn/maven.config` 默认 `-T 1C` 并行构建，在内存较小的机器上与其他模块并行时会因换页耗时数小时。本地全量构建可以先排除它，再单独运行：

```bash
./mvnw -B test -Dtest='!OptionalDependencyIsolationTest' -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -B -pl chaos-autoconfigure -Dtest=OptionalDependencyIsolationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## 2. CI 流水线

```text
.github/workflows/ci.yml       结构扫描、单测与覆盖率、发布治理、集成测试、生成工程验证、Python、示例冒烟
.github/workflows/codeql.yml   CodeQL 安全扫描（Java、Python）
.github/workflows/release.yml  示例服务镜像构建推送、Kubernetes 部署与回滚（见 deployment.md）
.github/dependabot.yml         Maven / GitHub Actions / pip 依赖更新
```

`ci.yml` 在 pull request 与 `main`、`master`、`develop` 分支 push 时执行，同一分支的新提交取消旧流水线。

| Job | 依赖 | 命令 | 说明 |
| --- | --- | --- | --- |
| `structure` | 无 | `scripts/verify-structure.sh` | 最先执行、快速失败 |
| `build` | structure | `./mvnw -B -Pchaos-coverage verify -Dtest='!OptionalDependencyIsolationTest'`；`python3 scripts/generate-configuration-reference.py --check`；`./mvnw -B -Pchaos-release -Dgpg.skip=true -DskipTests validate` | 单元与架构测试、依赖收敛、JaCoCo、配置参考是否最新、发布治理 |
| `isolation` | structure | 先 `install -DskipTests -pl chaos-autoconfigure -am`，再单独运行 `OptionalDependencyIsolationTest` | 可选依赖缺失时自动装配仍能启动 |
| `integration-test` | structure | `./mvnw -B -Pchaos-integration-test verify` | Testcontainers，runner 自带 Docker |
| `python` | structure | `pip install -e '.[test]' && pytest -q` | `chaos-python/chaos-tracing` |
| `archetypes` | build | `scripts/verify-generated-projects.sh` | 生成 3 个 archetype 与 10 套 CLI 模板并逐个 `mvn verify` |
| `smoke` | build | `scripts/smoke-examples-jwt.sh` | 只在 `main` / `master` push 或手动触发时执行 |

质量门禁：

- 单元测试与架构测试；Maven Enforcer（JDK `[21,22)`、Maven `3.9+`、`dependencyConvergence`）；发布治理 `requirePluginVersions`。
- 结构扫描：禁止 `package-info.java`、`spring.factories`，starter 模块禁止 Java 代码；代码与配置中禁止 `TODO`、`FIXME`、`伪代码`、
  `System.out`、`printStackTrace`，Java 中禁止 `RedisUtil`。Markdown 不参与扫描。
- 配置参考：[configuration-reference.md](configuration-reference.md) 由编译期配置元数据生成，过期时 `build` 失败。修改 `@ConfigurationProperties`、
  字段 Javadoc 或 `additional-spring-configuration-metadata.json` 后重新生成：

  ```bash
  ./mvnw -B -DskipTests compile
  python3 scripts/generate-configuration-reference.py
  ```

- 配置模板：`docs/templates` 下的模板由 `ConfigurationTemplatesTest` 校验，配置项必须存在于元数据中且能绑定到属性类。

## 3. 覆盖率与 Javadoc

```bash
./mvnw -B -Pchaos-coverage verify
```

报告位于各模块 `target/site/jacoco/index.html`。全局下限属性 `chaos.coverage.minimum` 默认 `0.00`；各 Java 模块在自己的 `pom.xml` 中
通过 `chaos.coverage.instruction.minimum` / `chaos.coverage.branch.minimum` 设置模块门槛（常见为 70% / 55%）。

Javadoc 校验（`doclint=all,-missing`，由属性 `chaos.javadoc.doclint` 控制）：

```bash
./mvnw -B -pl '!chaos-dependencies,!chaos-boot-parent' org.apache.maven.plugins:maven-javadoc-plugin:3.12.0:javadoc
```

## 4. 集成测试

`chaos-integration-test` profile 通过 `build-helper-maven-plugin` 把 `src/integration-test/java` 加入测试源码，由 `maven-failsafe-plugin` 执行 `**/*IT.java`。

```bash
./mvnw -B -Pchaos-integration-test verify
./mvnw -B -Pchaos-integration-test -pl chaos-data/chaos-redis -am verify   # 单个模块
```

| 模块 | 测试类 | 基础设施 | 验证点 |
| --- | --- | --- | --- |
| `chaos-redis` | `RedisInfrastructureIT` | Redis | 分布式锁、幂等 key 与响应快照、滑动窗口限流、Lua 脚本 |
| `chaos-security-redis` | `RedisJwtRevocationServiceIT` | Redis | 跨实例共享 JWT 黑名单与 TTL 过期 |
| `chaos-security-redis` | `RedisAuthorizationPolicySourceIT` | Redis | Redis 动态 ABAC 策略加载与更新 |
| `chaos-mybatis` | `MybatisTenantInfrastructureIT` | MySQL | 多租户拦截器真实 SQL 改写 |
| `chaos-mybatis` | `DataChangeMySqlIT` | MySQL | 数据变更记录读取旧值；加密列存密文、读取时解密 |
| `chaos-process` | `JdbcProcessEngineMySqlIT` / `JdbcProcessEnginePostgreSqlIT` | MySQL / PostgreSQL | 在真实数据库上运行完整的流程引擎契约（与 H2 单元测试同一套 `ProcessEngineContractTest`） |
| `chaos-process` | `JdbcSagaRecoveryMySqlIT` | MySQL | 两个节点同时恢复同一个崩溃的 Saga，只有一个执行补偿 |
| `chaos-service` | `ServiceJdbcMySqlIT` | MySQL | 两个节点并发分配 1000 个单号无重复；文件任务读写与中断标记 |
| `chaos-audit` | `JdbcAuditMySqlIT` | MySQL | 审计 JSON 属性、`LIKE` 前缀转义、按保留期分批删除 |
| `chaos-redis` | `RedisSequenceAndPushIT` | Redis | 单号计数器 INCR 与过期；SSE 推送跨实例转发 |
| `chaos-security-redis` | `RedisNonceStoreIT` | Redis | API 签名 nonce 跨实例只能使用一次 |
| `chaos-mq` | `KafkaRoundTripIT` | Kafka | 发布端写入的消息 ID、标签、租户头由消费端适配器完整还原 |

这些测试依赖 Docker，在 CI 的 `integration-test` 作业中运行；本地没有 Docker 时只能编译（`-Pchaos-integration-test test-compile`）。

尚未覆盖：RocketMQ、MinIO / OSS、Outbox 在 MySQL 上的完整投递链路、PostgreSQL 上除流程引擎以外的 JDBC 存储。RocketMQ 需要 NameServer 与 Broker，
建议单独的 profile 与 CI 分组，避免拖慢基础链路。

约束：集成测试统一命名 `*IT`，放在 `src/integration-test/java`；Testcontainers 只在集成测试中使用，不进入 starter 依赖。

## 5. 生成工程验证

```bash
scripts/verify-generated-projects.sh
```

先执行 `./mvnw install -DskipTests`（**写入本机 `~/.m2`**：生成的独立工程只能从本地仓库解析 chaos 坐标），再：

1. 用 3 个 archetype 生成工程到 `target/archetype-it/`；
2. 用 `scripts/chaos create project` 生成 10 套模板到 `target/cli-template-it/`；
3. 在每个生成的工程中执行 `mvn verify`（工程内放置空 `.mvn`，避免继承本仓库的 `maven.config`）。

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `SKIP_INSTALL` | `false` | 本地仓库已是当前代码时跳过安装 |
| `OFFLINE` | `false` | 生成与验证时使用 `-o` |
| `ONLY` | 空 | `archetypes` 或 `cli`，只验证一类 |
| `ARCHETYPES` | `web-service gateway auth-server` | 要验证的 archetype |
| `CLI_TEMPLATES` | 全部 10 套 | 要验证的 CLI 模板 |

## 6. 示例链路冒烟

```bash
scripts/smoke-examples-jwt.sh
```

一次性打包 `example-auth-server`、`example-order`（order-server）、`example-gateway` 后以 `java -jar` 启动，验证：
三个服务的就绪检查、password grant 获取 JWT、经网关查询与创建订单、大额订单被 ABAC 策略拒绝、三个服务的 `/actuator/prometheus`。

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `AUTH_PORT` / `ORDER_PORT` / `GATEWAY_PORT` | `9000` / `8081` / `8080` | 服务端口 |
| `SMOKE_WAIT_ATTEMPTS` / `SMOKE_WAIT_INTERVAL` | `150` / `2` | 就绪检查次数与间隔（秒） |
| `SMOKE_SKIP_BUILD` | `false` | 已打包时跳过构建 |
| `SMOKE_HEALTH_PATH` | `/actuator/health/readiness` | 就绪检查路径 |

前提：JDK 21；本机 `localhost:6379` 有可用 Redis（订单服务引入 `chaos-redis-starter`，Redisson 启动即连接，CI 通过 `services.redis` 提供）；
不需要 Nacos。日志输出到 `target/smoke-logs`。
