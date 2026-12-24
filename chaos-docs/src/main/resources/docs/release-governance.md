# chaos-framework 发布治理

## 目标

发布治理用于保证 `chaos-framework` 作为企业级基础框架被业务系统稳定引用。治理重点不是把发布流程做复杂，而是把版本兼容、依赖收敛、API 变更和 starter 依赖边界固化为可检查规则。

## 版本兼容矩阵

| chaos-framework | JDK | Spring Boot | Spring Cloud | Spring Cloud Alibaba | Maven | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| `4.0.x`–`4.4.x` | `21` | `4.2.x`（当前 `4.2.0`） | `2026.0.x`（当前 `2026.0.0`） | `2025.1.0.0` | `3.9+` | 当前开发线 |
| `1.0.x`–`3.0.x` | `21` | `3.5.x`（最终 `3.5.16`） | `2025.0.x`（`2025.0.3`） | `2025.0.0.0` | `3.9+` | Spring Boot 3.5 已于 2026-06-30 结束开源支持，仅做安全修复 |

说明：

- Spring Cloud `2026.0.x` 与 Spring Boot `4.2.x` 对齐。补丁版本（含安全修复）应及时跟进，由维护者在规划版本时检查。
- Spring Cloud Alibaba 尚无面向 Boot 4.2 的版本，暂用面向 Boot 4.0 的 `2025.1.0.0`；其 `2026.0.x` 发布后升级。
- 跳过 Spring Boot 4.0：其开源支持在 2026-12-31 结束。
- 如果业务系统必须固定在 Spring Boot `3.4.x`，应切换到 Spring Cloud `2024.0.x`，并在独立兼容分支验证。
- JDK 范围由 Maven Enforcer 固定为 `[21,22)`，避免编译产物误用更高版本 API。

## 版本号管理

整个工程使用 Maven CI friendly 版本：

- 所有 POM 的版本（含 `<parent>` 中的版本）写作 `${revision}`。
- 默认值位于 `.mvn/maven.config`：`-Drevision=4.4.0`。发布新版本只需修改这一处，或临时 `-Drevision=<版本>` 覆盖。
- `flatten-maven-plugin`（`resolveCiFriendliesOnly`）在 `process-resources` 阶段生成 `.flattened-pom.xml`，
  install/deploy 出去的 POM 中 `${revision}` 已被替换为真实版本，下游可以正常解析 parent 和 BOM。

## 依赖版本唯一来源

```text
chaos-dependencies/pom.xml   无 parent 的公共 BOM：Spring Boot/Cloud/Alibaba/Testcontainers BOM import、三方库版本、全部 chaos artifact
pom.xml (chaos-parent)       parent 为 chaos-dependencies，只维护构建插件、Enforcer、测试/覆盖率/发布 profile
```

- 升级 Spring Boot、Spring Cloud 或三方库，只修改 `chaos-dependencies/pom.xml` 的 properties。
- 模块 POM 中引用 chaos 模块或受管三方库时不写 `<version>`。
- `chaos-architecture-tests` 的架构测试会双向校验 BOM：不得缺少真实模块，也不得声明仓库中不存在的模块；根 POM 不得再声明 `dependencyManagement`。

## 发布前检查

普通本地开发执行：

```bash
./mvnw -B test
```

发布候选执行（含 API 兼容检查、source/javadoc 附件）：

```bash
./mvnw -B -Pchaos-release -Dgpg.skip=true verify
```

真实发布分两种目标，制品相同，只是上传方式不同：

```bash
# Maven Central Portal：叠加 chaos-publish-central profile（必须签名）
./mvnw -B -Pchaos-release,chaos-publish-central -Dgpg.skip=false \
  -Dchaos.project.url=https://github.com/<owner>/<repo> \
  -Dchaos.scm.connection=scm:git:https://github.com/<owner>/<repo>.git \
  deploy

# 企业私服（Nexus / Artifactory）：只用 chaos-release，由 maven-deploy-plugin 上传
./mvnw -B -Pchaos-release deploy \
  -DaltDeploymentRepository=<server id>::https://nexus.example.com/repository/maven-releases
```

本地手工发布到私服等价于 `mvn -Pchaos-release deploy -DaltDeploymentRepository=...`。

> **4.4.0 起的变化**：`central-publishing-maven-plugin` 从 `chaos-release` 移到了独立的 `chaos-publish-central` profile。
> 该插件以 extension 方式接管 `deploy` 阶段并禁用 `maven-deploy-plugin`，留在 `chaos-release` 里就无法把同一批制品发布到私服。
> 以前用 `-Pchaos-release deploy` 发布到 Central 的命令需要加上 `,chaos-publish-central`。
> 私服地址统一走 `altDeploymentRepository`：`chaos-dependencies` 没有 parent，继承不到根 POM 的 `distributionManagement`。

发布前提：

- 发布到 Central：`~/.m2/settings.xml` 中配置 `<server><id>central</id>` 的 Portal token；发布到私服：配置与 `altDeploymentRepository` 中 server id 同名的 `<server>`。
- `chaos-dependencies/pom.xml` 中 `chaos.project.url`、`chaos.scm.connection`、`chaos.scm.developer-connection` 指向真实仓库（enforcer 在 deploy 阶段校验）。
  `chaos-release` profile 在 `deploy` 阶段用 Enforcer `requireProperty` 拦截占位值。
- `central-publishing-maven-plugin` 配置为 `autoPublish=false`，上传后需要在 Portal 上人工确认发布。
- `chaos-examples`、`chaos-architecture-tests`、`chaos-benchmarks`、`chaos-docs` 设置了 `maven.deploy.skip=true`，不会被发布；`chaos-archetypes` 作为 Maven 工程脚手架随版本发布，但不进入运行时公共 BOM。

## API 兼容检查

API 兼容检查使用 `japicmp-maven-plugin`，绑定在 `chaos-release` profile 的 `verify` 阶段，普通 `test` 不运行。

```bash
./mvnw -B -Pchaos-release \
  -Dchaos.release.compareVersion=1.0.1 \
  -Dgpg.skip=true \
  verify
```

- **1.0.0 是首个对外发布版本，没有可比基线**，当时 `chaos.api.check.skip` 为 `true`。从 1.0.1 起检查已启用
  （`chaos.api.check.skip=false`），每次发布前把 `chaos.release.compareVersion` 设为上一个已发布版本。
- 按语义化版本判定是否阻断（`breakBuildBasedOnSemanticVersioning=true`）：插件比较基线版本与当前 `revision`，
  `PATCH` 升级出现任何 API 变化、`MINOR` 升级出现不兼容变更时阻断；`MAJOR` 升级允许不兼容变更。
- 基线制品在仓库中不存在（新模块、首次发布、私服未同步）时 japicmp 自动跳过（`ignoreMissingOldVersion=true`），不会阻断构建；
  但“本该有基线却没解析到”由 `scripts/verify-api-compatibility.sh` 判定为失败，见下文[防止门禁空转](#防止门禁空转)。
- pom 打包模块（聚合 pom、starter）自动跳过（`skipPomModules=true`）。
- `-Dchaos.api.check.skip=true` 仍可临时跳过检查，但只应用于排查插件问题，不作为大版本发布的常规手段。

### 首版 API（`@Beta`）

`com.chaos.core.annotation.Beta` 标记首版、仍可能调整的公开类型。japicmp 通过 `<exclude>@com.chaos.core.annotation.Beta</exclude>` 不检查这些类型，
因此它们可以在 MINOR 版本中做不兼容修改；业务可以使用，升级时需阅读 CHANGELOG 中对应能力的说明。能力经过生产验证、接口稳定后移除注解，从此纳入兼容检查。

当前版本标注 `@Beta` 的全部 **62 个**公开类型：

| 能力域 | 数量 | 标注 `@Beta` 的公开类型 |
| --- | --- | --- |
| 流程引擎 / Saga | 17 | `ProcessEngine`、`DefaultProcessEngine`、`ProcessStore`、`ProcessDefinition`、`ProcessNode`、`ProcessTransition`、`MultiInstance`、`ProcessCondition`、`ProcessServiceTask`、`ProcessTaskQuery`、`ProcessTaskTransferCommand`、`ProcessInstanceOperation`、`ProcessTimeoutPolicy`、`ProcessTimeoutAction`、`SagaDefinition`、`SagaStateRepository`、`SagaInstance` |
| 开放接口签名 | 6 | `ApiSignatureVerifier`、`ApiSignatures`、`ApiCredential`、`ApiCredentialProvider`、`NonceStore`、`ApiSignatureProperties` |
| 字段加密与盲索引 | 5 | `FieldEncryptor`、`EncryptedStringTypeHandler`、`BlindIndex`、`BlindIndexMybatisInterceptor`、`FieldReencryptionService` |
| 业务单号 | 3 | `BusinessNumberGenerator`、`BusinessNumberRule`、`SequenceStore` |
| 字典与特性开关 | 6 | `Dict`、`DictionaryProvider`、`DictEnum`、`ContextAwareCompositeDictionaryProvider`、`FeatureFlags`、`FeatureRule` |
| 服务端推送（SSE 与一次性票据） | 12 | `PushRelay`、`PushMessage`、`PushTicket`、`PushTicketStore`、`InMemoryPushTicketStore`、`RedisPushTicketStore`、`PushService`、`PushReplayHandler`、`PushTicketAuthenticationFilter`、`PushTicketResponse`、`ReactivePushService`、`ReactivePushReplayHandler` |
| 数据变更追踪 | 2 | `TrackChanges`、`DataChange` |
| 异步文件任务与消息通知 | 8 | `FileTaskService`、`FileTaskJob`、`FileTaskContext`、`FileTaskRepository`、`ExcelFileTaskHelper`、`NotificationService`、`NotificationChannel`、`Notification` |
| 操作日志 / 审计查询 / 消费端幂等 | 3 | `OperationLog`、`JdbcAuditEventRepository`、`ReliableMessageConsumerFactory` |

注解只约束 Java API；配置属性（`chaos.*`）的改名或删除仍按 CHANGELOG 的“迁移”小节说明。

### 防止门禁空转

japicmp 被跳过时**不输出任何内容**，发布日志和真跑过一遍长得一模一样。发布到 Maven Central 不可撤销，
所以 `chaos-release` profile 在 `validate` 阶段用 enforcer 拦住两种空转：

| 情况 | 结果 |
| --- | --- |
| `revision != 1.0.0` 但 `chaos.api.check.skip` 仍为 `true` | 构建立即失败，提示改哪两个属性 |
| `chaos.release.compareVersion` 与 `revision` 相同 | 构建立即失败（拿自己和自己比，永远零差异通过） |

enforcer 管不到第三种：基线制品在仓库中不存在时 `ignoreMissingOldVersion=true` 会让检查静默消失。
发布验证跑完后用脚本确认检查真的执行过：

```bash
./mvnw -B -Pchaos-release -Dchaos.api.check.skip=false \
       -Dchaos.release.compareVersion=1.0.1 -Dgpg.skip=true verify
scripts/verify-api-compatibility.sh 1.0.1
```

脚本统计有多少个发布模块产出了兼容性报告：

- 一个都没有：直接失败并列出常见原因。
- 有模块缺报告，且仓库里有标签 `v<基线版本>`：脚本读取该标签下的模块列表。基线里不存在的是新模块，列出后放行；
  **基线里存在却没有报告的模块视为检查被静默跳过，直接失败**。
- 有模块缺报告，但没有该标签（浅克隆、未打标签）：无法区分，只告警；加 `--strict` 时失败（发布流水线使用）。

#### 基线制品从哪里来

japicmp 通过 Maven 解析 `com.chaos:<模块>:<基线版本>`：先查本地仓库，再查 settings 中配置的远程仓库。
框架的历史版本**目前不在 Maven Central 上**（`com.chaos:chaos-core:4.2.0` 返回 404），直接跑只会全部跳过。
所以 CI 和发布流水线先执行：

```bash
scripts/install-api-baseline.sh 4.2.0
```

它在本地仓库没有基线时，从标签 `v4.2.0` 检出一份工作区，不跑测试地 `install` 到本地仓库。
基线发布到私服或 Central 之后，这一步会因为本地仓库已有制品（或可改为直接解析）而变成空操作。

#### CI 中的执行位置

| 流水线 | 作业 | 做什么 |
| --- | --- | --- |
| `ci.yml`（PR / 手动） | `API Compatibility` | 安装基线 → `-Pchaos-release verify`（可发布模块，跳过测试）→ `verify-api-compatibility.sh` |
| `publish.yml`（`v*` 标签） | `Verify Release Candidate` | 同上，带完整测试，并使用 `--strict` |

`build` 作业里的 `-Pchaos-release ... validate` / `package` 只验证治理规则、Javadoc 与 SBOM，执行不到 `verify` 阶段的 japicmp。

规则：

- `PATCH` 版本不得破坏二进制兼容。
- `MINOR` 版本允许新增 API，不允许删除公开 API。
- `MAJOR` 版本允许破坏性变更，但必须在 `CHANGELOG.md` 标出迁移说明。
- `*-starter` 不承载 Java API，因此不作为业务扩展点设计。

## BOM 治理

业务系统只需要导入 `chaos-dependencies`：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.chaos</groupId>
            <artifactId>chaos-dependencies</artifactId>
            <version>${chaos.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

BOM 管理：

- 所有可被业务直接引用的核心 artifact。
- 所有 starter artifact。
- `chaos-autoconfigure`（单一自动装配模块），供内部组合和高级扩展使用。
- 框架使用、但 Spring Boot / Spring Cloud BOM 未管理的三方库版本（MyBatis-Plus、Redisson、springdoc、jjwt、MinIO、OSS、RocketMQ、nimbus-jose-jwt、oauth2-oidc-sdk 等）。

BOM 不包含：`chaos-architecture-tests`（仓库内部架构测试，不发布）、`chaos-benchmarks`（微基准测试套件，不发布）、`chaos-examples`（示例服务，不发布）、`chaos-docs`（文档模块，不发布）、`chaos-archetypes`（Maven 项目生成器，发布但通过 `archetype:generate` 直接引用坐标，不作为运行时依赖进入 BOM）、`chaos-boot-parent` 及各 `*-parent` 聚合 POM（BOM 只管理当前有效运行时与测试支持坐标）。

## Starter 依赖树

`chaos-autoconfigure` 中的 chaos 功能库与三方框架全部声明为 `optional`，全部 **18 个 Starter**（3 个场景 starter + 15 个能力 starter）显式带入 `chaos-autoconfigure`、对应功能库和所需框架：

| Starter | 层级 | 聚合依赖 | 使用场景 |
| --- | --- | --- | --- |
| `chaos-web-service-starter` | 场景 | `chaos-web-starter`、`chaos-security-starter`、`chaos-tenant-starter`、`chaos-audit-starter`、`chaos-observability-starter`、`chaos-application-starter` | Servlet 业务服务一站式入口（推荐） |
| `chaos-gateway-starter` | 场景 | `chaos-autoconfigure`、`chaos-gateway`、`chaos-security-api`、`chaos-security-redis`、`chaos-tenant`、`chaos-audit`、Spring Cloud Gateway、OAuth2 Resource Server、`oauth2-oidc-sdk`、Actuator、Prometheus、Validation | WebFlux API 流量网关 |
| `chaos-authorization-starter` | 场景 | `chaos-autoconfigure`、`chaos-authorization`、`chaos-security-redis`、`chaos-audit`、Spring MVC、Security、Authorization Server、Data Redis、Actuator、Prometheus、Validation | OAuth2 统一授权服务器 |
| `chaos-application-starter` | 能力 | `chaos-autoconfigure`、`chaos-service`、`chaos-trace`、`spring-tx`、Cache、AOP、Retry、Validation、Actuator AutoConfigure、Prometheus、`context-propagation` | 应用层能力与非 Web 后台消费者/定时任务 |
| `chaos-web-starter` | 能力 | `chaos-autoconfigure`、`chaos-web`、Spring MVC、Validation、Actuator、SpringDoc OpenAPI WebMVC UI | Servlet Web 基础治理 |
| `chaos-security-starter` | 能力 | `chaos-autoconfigure`、`chaos-security`、`chaos-security-redis`、`chaos-audit`、OAuth2 Resource Server、`oauth2-oidc-sdk`、AOP、Validation | Servlet 资源服务器、RBAC/ABAC 与数据权限 |
| `chaos-tenant-starter` | 能力 | `chaos-autoconfigure`、`chaos-tenant`、Validation | 多租户上下文、套餐配额与入口状态准入 |
| `chaos-audit-starter` | 能力 | `chaos-autoconfigure`、`chaos-audit`、Validation | 结构化/异步审计、操作日志与可选 JDBC 审计 |
| `chaos-observability-starter` | 能力 | `chaos-autoconfigure`、`chaos-trace`、Actuator、Prometheus、`logstash-logback-encoder` | W3C 链路追踪、JSON 日志编码与监控指标 |
| `chaos-cloud-starter` | 能力 | `chaos-autoconfigure`、`chaos-trace`、`chaos-http-client`、OpenFeign、LoadBalancer、Validation | Servlet 跨服务 HTTP/Feign 调用与灰度/熔断治理 |
| `chaos-cloud-reactive-starter` | 能力 | `chaos-autoconfigure`、`chaos-web-reactive`、`chaos-trace`、`chaos-tenant`、`chaos-security-api`、`chaos-security-redis`、WebFlux、OAuth2 Resource Server / JOSE、`oauth2-oidc-sdk`、LoadBalancer、Actuator、Validation | WebFlux 响应式业务服务（与 Gateway 互斥自动让位） |
| `chaos-cloud-nacos-starter` | 能力 | `chaos-autoconfigure`、Nacos Discovery、Nacos Config、`jackson-dataformat-yaml`、Validation | Nacos 服务发现、配置中心与网关动态路由 |
| `chaos-mybatis-starter` | 能力 | `chaos-autoconfigure`、`chaos-mybatis`、MyBatis-Plus、JSQLParser、Validation | 数据访问、多租户行/库/Schema 隔离、数据权限、字段加密 |
| `chaos-redis-starter` | 能力 | `chaos-autoconfigure`、`chaos-redis`、Redisson、Caffeine、Validation | 分布式锁、幂等、集群限流、两级缓存、SSE 转发、单号计数 |
| `chaos-mq-starter` | 能力 | `chaos-autoconfigure`、`chaos-mq`（含可选 JDBC Outbox / Kafka / RocketMQ 适配器）、Jackson Databind、Validation | 可靠消息 Outbox 投递与消费端幂等 |
| `chaos-process-starter` | 能力 | `chaos-autoconfigure`、`chaos-process`（内存仅开发 / 可选 JDBC 持久化存储）、Spring Boot Starter、Validation | 状态机、分布式流程引擎与 Saga 编排 |
| `chaos-ai-starter` | 能力 | `chaos-autoconfigure`、`chaos-ai`（OpenAI 兼容适配器；Claude 需另引 `anthropic-java`）、Jackson、Validation | 对话模型：国产模型、私有化部署、Claude，回退、配额、脱敏、指标与审计 |
| `chaos-storage-starter` | 能力 | `chaos-autoconfigure`、`chaos-storage`（本地 / 可选 MinIO / OSS 适配器）、Validation | 统一对象存储与上传安全校验 |
| `chaos-excel-starter` | 能力 | `chaos-autoconfigure`、`chaos-excel`、Validation | Apache POI 流式导入导出、模板下拉、字典映射与错误报告 |

典型 Web 业务服务的组合（场景 starter + 能力 starter，选型说明见 [chaos-starters](modules/chaos-starters.md)）：

```xml
<dependency><groupId>com.chaos</groupId><artifactId>chaos-web-service-starter</artifactId></dependency>
<dependency><groupId>com.chaos</groupId><artifactId>chaos-redis-starter</artifactId></dependency>
```

`chaos-boot-parent`（packaging pom）作为业务应用推荐 parent 发布，以 `chaos-dependencies` 为 parent，不进入 BOM。

约束：

- starter 只做依赖聚合，不允许出现 `src/main/java`。
- 业务示例只能依赖 starter，不直接依赖 `chaos-autoconfigure`；库模块不得依赖 `chaos-autoconfigure`。
- autoconfigure 只负责条件装配，不承载业务流程。
- 承载 `@ConfigurationProperties` 的模块（无论是库模块还是 `chaos-autoconfigure`）必须引入 `spring-boot-configuration-processor`（optional）。

## Changelog 规范

每次发布必须更新仓库根目录 `CHANGELOG.md`，统一使用中文标题：未发布的变更先记录在 `## 未发布` 下，正式发版时改为 `## X.Y.Z — YYYY-MM-DD`。

推荐二级分类标题（与 `CHANGELOG.md` 保持一致）：

- `### 变更与生产安全加固`：兼容性调整、默认行为变化或安全门禁升级（升级时需重点关注）。
- `### 新增`：新增模块、Starter、SPI 或闭环能力。
- `### 修复`：缺陷与边界修复。
- `### 废弃` / `### 移除`：即将废弃或已移除的公开 API 与配置属性。

## 发布验收清单

- `./mvnw -B test` 通过。
- `./mvnw -B -Pchaos-integration-test verify` 通过。
- `./mvnw -B -Pchaos-release -Dgpg.skip=true verify` 通过（含 API 兼容检查）。
- `.mvn/maven.config` 中的 `revision` 与 `CHANGELOG.md` 顶部版本、`chaos-tracing` 版本一致，`chaos.release.compareVersion` 指向上一个已发布版本（`python3 scripts/check-release-versions.py`，CI 的 structure 作业每次执行）。
- 每个已发布版本都有对应的 `vX.Y.Z` 标签。
- `chaos-dependencies` 覆盖全部对外 artifact，且不含不存在的 artifact（架构测试保证）。
- 所有 autoconfigure 都存在 `AutoConfiguration.imports`。
- 不存在 `spring.factories`。
- 所有 starter 均无 Java 代码。
- 示例工程不直接依赖 autoconfigure。
- `CHANGELOG.md` 已更新。
- 版本兼容矩阵已确认。

## 版本一致性

版本号出现在四处，必须同时改：

| 位置 | 内容 |
| --- | --- |
| `.mvn/maven.config` | `-Drevision=<版本>`，所有 POM 的版本来源 |
| `CHANGELOG.md` | 顶部的 `## <版本> — <日期>` |
| `chaos-python/chaos-tracing/pyproject.toml` | `version`（`scripts/check-python-version.py --fix` 可同步） |
| `pom.xml` | `chaos.release.compareVersion`：上一个已发布版本，即早于当前版本的最高 git 标签 |

`scripts/check-release-versions.py` 校验这四处：

- 前三者不一致，或 `compareVersion` 不等于“早于 revision 的最高标签”：失败。
- CHANGELOG 里有已发布版本却没有对应标签：默认告警，`--strict-tags` 时失败。补打历史标签需要维护者确认对应的提交，脚本不会代劳。
- `--expect <版本>`：额外要求 revision 等于给定版本，发布流水线用它核对标签。

发布一个版本的顺序：改 `revision`、CHANGELOG、pyproject → 合并 → 在该提交上打 `v<版本>` 标签并推送 →
下一个开发周期开始时把 `chaos.release.compareVersion` 改为刚发布的版本。

## 发布流水线

推送 `v*` 标签触发 `.github/workflows/publish.yml`（示例服务镜像的构建与部署仍在 `release.yml`，互不依赖）：

1. **Verify Release Candidate**：核对标签与 revision、版本一致性、结构治理 → 安装 API 基线 →
   `-Pchaos-release verify`（单元测试、enforcer、source/javadoc/SBOM、japicmp）→ `verify-api-compatibility.sh --strict`。
2. **Publish Maven Artifacts**（环境 `maven-release`）：按 `MAVEN_PUBLISH_TARGET` 发布到 Central 或私服。
3. **Publish chaos-tracing To PyPI**（环境 `pypi`）：ruff / mypy / pytest / build 后上传。

手动触发（`workflow_dispatch`）默认 `dry-run`，只执行第 1 步；从分支手动触发时不允许发布。

需要在仓库中配置：

| 类型 | 名称 | 说明 |
| --- | --- | --- |
| Environment | `maven-release`、`pypi` | 建议都配置人工审批 |
| Variable | `MAVEN_PUBLISH_TARGET` | `central`（默认）或 `repository` |
| Variable | `MAVEN_RELEASE_REPOSITORY_URL` | 目标为 `repository` 时必填，必须是 https |
| Variable | `MAVEN_RELEASE_REPOSITORY_ID` | 可选，默认 `chaos-releases` |
| Variable | `PYPI_REPOSITORY_URL` | 可选，默认官方 PyPI |
| Variable | `PUBLISH_PYTHON` | 可选，`false` 时跳过 PyPI |
| Secret | `MAVEN_USERNAME`、`MAVEN_PASSWORD` | Central Portal user token 或私服账号 |
| Secret | `MAVEN_GPG_PRIVATE_KEY`、`MAVEN_GPG_PASSPHRASE` | 发布到 Central 必填；私服不填则不签名 |
| Secret | `PYPI_API_TOKEN` | 可选；不填时使用 PyPI Trusted Publishing |

下游服务应依赖已发布到仓库的版本，而不是本机 `./mvnw install` 的产物：本地仓库里的同版本 jar 不会随框架代码更新，
很容易解析到过期制品。

## chaos-python 发布

`chaos-python/chaos-tracing` 是独立的 pip 包，不参与 Maven 构建，但**版本与 Java 框架保持一致**。

| 项 | 说明 |
| --- | --- |
| 坐标 | PyPI `chaos-tracing` |
| 版本 | 与 `.mvn/maven.config` 的 `-Drevision` 相同，由 `scripts/check-python-version.py` 在 CI 校验 |
| 兼容性 | `chaos-tracing X.Y.Z` 对应 chaos 框架 `X.Y.Z`；trace 传播格式遵循 W3C Trace Context，跨小版本兼容 |
| 质量门禁 | CI `python` job 执行 ruff、mypy（strict）、pytest 与版本一致性校验 |

版本变更：

```bash
# 改完 .mvn/maven.config 的 revision 后同步 Python 包版本
python3 scripts/check-python-version.py --fix
```

发布由 `publish.yml` 的 `Publish chaos-tracing To PyPI` 作业完成（见[发布流水线](#发布流水线)）。需要手工发布时：

```bash
cd chaos-python/chaos-tracing
python3 -m build
python3 -m twine upload dist/*
```

## SBOM

`chaos-release` profile 在 `package` 阶段生成 CycloneDX 物料清单（`target/*-cyclonedx.{json,xml}`），
随构件一起发布。CI 的 build job 会验证 SBOM 能正常生成，避免发布当天才发现插件配置有问题。

## 依赖漏洞门禁

- CodeQL 扫描本仓库源码，**不覆盖依赖的已知漏洞**。
- PR 上由 `actions/dependency-review-action` 拦截引入 high 及以上漏洞的依赖变更（只看增量），失败时把摘要评论到 PR。
- **存量依赖**由 `dependency-scan.yml` 每天扫描一次：生成聚合 CycloneDX SBOM（只含 compile / runtime 依赖），
  用 OSV-Scanner 比对 OSV 漏洞库，发现漏洞时作业失败，SBOM 与报告作为产物保留 30 天。
  修改 `chaos-dependencies/pom.xml` 的 PR 也会触发。确认为误报或暂不可修复的条目写进仓库根目录的 `osv-scanner.toml`
  （`[[IgnoredVulns]]`，必须带 `reason` 和 `ignoreUntil`）。
- `renovate.json` 只开启安全更新（`vulnerabilityAlerts` / `osvVulnerabilityAlerts`）并合并成一个 PR；常规版本升级保持关闭，
  由维护者按版本规划进行。启用需要在仓库上安装 Renovate App。
- 所有 GitHub Actions 都钉到提交哈希（行尾注释为对应版本），由 Renovate 每周同步。
- 根 POM enforcer 的 `bannedDependencies` 直接禁止一批已知有严重漏洞或已被取代的坐标。
