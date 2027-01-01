# Chaos CLI 命令行工具使用手册

`chaos-cli`（启动入口 `scripts/chaos`）提供四类工作流：创建工程、从表结构生成代码、生成 Docker / Kubernetes 清单、工程体检。
CLI 不进入任何运行时依赖，完整帮助以 `./scripts/chaos --help` 的输出为准。

---

## 1. 运行方式

```bash
./scripts/chaos --version      # 输出 CLI 所属框架版本（构建时注入）
./scripts/chaos --help
```

首次运行若 `chaos-cli` 尚未编译，脚本会自动执行一次 Maven 构建。也可以把 `scripts` 加入 `PATH`，或把 `scripts/chaos` 软链为 `framework`。

---

## 2. `chaos create`：创建工程

```bash
./scripts/chaos create project mall-order \
  --template ddd \
  --group-id com.acme.mall \
  --package com.acme.mall.order \
  --output ./workspace
```

| 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `project` / `service` / `module` | 必填 | 创建粒度：`project` / `service` 创建独立根工程；`module` 在父目录存在聚合 `pom.xml`（`packaging=pom` 或含 `<modules>`）时自动生成继承父 POM 的子模块，并将 `<module><name></module>` 自动注册写入父 `pom.xml` |
| `<name>` | 必填 | 工程或子模块名，同时作为 `artifactId` 与 `spring.application.name` |
| `--template` | `ddd` | 支持全部 **11 套工程模板**，见下表 |
| `--group-id` | `com.example` | Maven `groupId` |
| `--package` | `<group-id>.<name 去掉非字母数字>` | 基础包名 |
| `--output` | 当前目录 | 工程在 `<output>/<name>` 下生成（`create module` 时为父聚合工程所在目录） |
| `--dry-run` | 关闭 | 只列出将要创建的文件，不写盘、不改父 POM |

生成的独立工程以 CLI 所属的框架版本继承 `chaos-boot-parent`，包含启动类、`application.yml`、`application-prod.yml`（默认采用 **JWT 自包含令牌 + Redis JWT 黑名单撤销** 及独立内部管理端口 `management.server.port: 9090`）、多阶段分层 `Dockerfile`，
以及按 [设计文档规范](../standards/design-document-standards.md) 组织的 `docs/design`、`docs/adr` 模板
（`gateway`、`auth-server` 只含服务设计，其余模板含全部五类设计文档）。
模板只生成工程骨架；业务代码用 `chaos generate` 从表结构生成。

| 模板（共 11 套） | 引入的 starter | 额外生成 |
| --- | --- | --- |
| `ddd`（默认） | `chaos-web-service-starter`、`chaos-mybatis-starter`、`chaos-redis-starter` | `ArchitectureTest`（`DddArchitectureAssertions`） |
| `layered` | 同上 | `ArchitectureTest`（`LayeredArchitectureAssertions` 四层规范守卫） |
| `monolith` | 同上 | `ArchitectureTest`（DDD 分层与多业务包边界守卫） |
| `multi-tenant` | 同上 | `ArchitectureTest`；配置中开启 `chaos.tenant` 与 MyBatis 租户行隔离 |
| `api-service` | 同上 | 轻量 Servlet REST API 微服务骨架 |
| `reactive-service` | `chaos-cloud-reactive-starter`、`spring-boot-starter-data-redis-reactive` | WebFlux 响应式业务微服务骨架（JWT + Redis 黑名单、响应式限流/幂等、受治理 WebClient） |
| `job-worker` | `chaos-application-starter`、`chaos-mybatis-starter`、`chaos-redis-starter` | `job/SampleScheduledJob`（`DistributedJobRunner` 示例）与非 Web Worker `Dockerfile` |
| `microservice` | `chaos-web-service-starter`、`chaos-mybatis-starter`、`chaos-redis-starter`（位于 `-service` 子模块） | `-api` 契约模块（依赖 `chaos-core`，OpenFeign 为 optional，配合 `chaos generate api`）+ `-service` DDD 实现模块 |
| `mq-consumer` | `chaos-application-starter`、`chaos-mq-starter`、`chaos-redis-starter`、`spring-kafka` | `messaging/SampleEventConsumer`（Kafka 监听 + 上下文恢复 + 消费幂等）与非 Web Worker `Dockerfile` |
| `gateway` | `chaos-gateway-starter`、`chaos-redis-starter` | 路由、JWT 验签、Redis 黑名单与限流配置 |
| `auth-server` | `chaos-authorization-starter`、`chaos-redis-starter` | `token.type: jwt` + `jwk.store-type: redis` 共享密钥轮换与生产安全配置 |

在已有聚合父工程下追加新业务子模块示例：

```bash
cd ./mall-platform
./scripts/chaos create module mall-promotion --template layered --package com.acme.mall.promotion
```

每套模板都生成应用启动测试 `<应用名>ApplicationTests`，使用 `test` profile（`src/test/resources/application-test.yml`）
排除外部 Redis / Nacos，用 H2 代替数据库、关闭 Kafka 自动连接，无需本机中间件即可离线通过测试；与真实中间件的集成放在 `*IT` 集成测试中。

全部 **11 套模板**由 `scripts/verify-generated-projects.sh` 在 CI 中逐一生成并执行 `mvn verify`（包含启动测试与架构守卫单测）。

---

## 3. `chaos generate`：从表结构生成代码

```bash
# 离线 DDL，先预览差异（不写盘）
./scripts/chaos generate crud \
  --sql ./db/schema.sql \
  --tables t_trade_order,t_trade_item \
  --package com.acme.mall.order \
  --style ddd \
  --dry-run

# 直连数据库重新生成（保留 @chaos-preserve 保护区内的手工代码）
./scripts/chaos generate crud \
  --jdbc-url "jdbc:mysql://127.0.0.1:3306/mall_order" \
  --user root --password secret \
  --tables t_trade_order \
  --package com.acme.mall.order \
  --style ddd \
  --output ./mall-order
```

| 参数 | 默认值 | 说明 |
| --- | --- | --- |
| 目标 | 必填 | `entity`、`dto`、`vo`、`mapper`、`service`、`controller`、`test`（JUnit 5 单元测试）、`crud`（全部业务层 + 单测）、`api`（`*-api` 模块用的 `api.client.<实体>ApiClient` 与 `api.dto.<实体>DTO`） |
| `--sql` / `--jdbc-url` | 二选一 | DDL 文件或 JDBC 地址；JDBC 方式配合 `--user`、`--password` |
| `--tables` | 全部表 | 逗号分隔 |
| `--strip-prefix` | `t_,biz_,sys_` | 生成类名时去掉的表前缀 |
| `--style` | `ddd` | `ddd` 或 `layered` |
| `--package` | `com.example.module` | 基础包名 |
| `--author` | `Michael` | JavaDoc `@author` |
| `--service-name` | 包名最后一段 + `-service` | `api` 契约中 `@FeignClient(name)`，应等于提供方的 `spring.application.name` |
| `--overwrite` | `preserve` | 见下文 |
| `--template-dir` | 无 | 自定义模板目录，覆盖内置模板 |
| `--output` | 当前目录 | 输出目录 |
| `--dry-run` / `--diff` | 关闭 | 预览不写盘 / 输出 Unified Diff |

`--overwrite preserve` 时，生成器依据输出目录下 `.chaos-codegen/checksums.properties` 判断已有文件是否被手工修改：
只改了保护区内部的文件正常更新；保护区之外有修改或不是生成器创建的文件输出 `[CONFLICT]` 且不写入。
`skip` 跳过所有已存在文件，`force` 整体覆盖。详见 [代码生成器手册](codegen-guide.md)。

---

## 4. `chaos generate docker|k8s`：部署清单

```bash
./scripts/chaos generate docker --name mall-order --port 8081 --output ./mall-order
./scripts/chaos generate k8s --name mall-order --port 8081 --namespace mall-prod \
  --image registry.example.com/mall/mall-order:1.0.0 --output ./mall-order
```

- `docker` 生成 `Dockerfile`：多阶段构建、非 root 用户、分代 ZGC。
- `k8s` 生成 `k8s/<name>-deployment.yaml`，包含 `Deployment`（2 副本，startup / readiness / liveness 探针，`runAsNonRoot`）、
  `Service`、`HorizontalPodAutoscaler` 与 `PodDisruptionBudget`。副本数等参数在生成后的 YAML 中调整。
- 默认值：`--name chaos-app`、`--port 8080`、`--namespace chaos-system`。

---

## 5. `chaos doctor`：工程体检

```bash
./scripts/chaos doctor --dir ./mall-order
```

检查项：

- **POM 与依赖边界**：
  - 根目录存在 `pom.xml`，且继承 `chaos-boot-parent` 或导入 `chaos-dependencies` BOM；
  - 业务模块未直接依赖 `chaos-autoconfigure`（必须通过 `*-starter` 引入，开发规范 1.4）；
  - `chaos-test-support` 仅以 `test` scope 引入（开发规范 1.5）；
  - BOM 已管理的依赖（`com.chaos:chaos-*`、Spring、Micrometer、MyBatis-Plus、Redisson、JUnit/AssertJ）未重复声明 `<version>`，子模块未硬编码第三方版本号（开发规范 1.2）；
- **仓库结构禁令**：不存在 `package-info.java` 与过时的 `spring.factories`；
- **生产配置安全门禁（`application-prod*.yml/.properties`）**：
  - 未开启 `allow-unsafe-defaults=true` 或关闭 `chaos.production-safety.fail-fast=false`；
  - 开启 `trust-identity-headers` 时必须同时配置 `trusted-proxies`；
  - 未残留明文 `{noop}` 密钥、占位 BCrypt 摘要（`replaceWithRealBcryptDigest`）或 `localhost` / `127.0.0.1` 的 `issuer` / `jwk-set-uri` / `introspection-uri`；
- **Java 源码开发规范（`CodeConventionChecker`）**：`src/main/java` 去除注释后满足 [开发规范](../standards/development-standards.md) 可机械判断的条款——禁止路径传参（`@PathVariable`、映射路径中的 `{...}`，5.2）、只允许 `GET` 与 `POST`（5.3）、`GET` 的 `@RequestParam` 不超过 3 个（5.4）、Mapper 接口不写 `@Select`/`@Insert`/`@Update`/`@Delete` 注解 SQL（16.1）、不使用 `JdbcTemplate` / `JdbcClient`（标注 `@SuppressWarnings("chaos-jdbc")` 的类除外，16.1）、不向 `last`/`apply`/`inSql` 等方法拼接 SQL 字符串（16.2）。问题精确定位到文件与行号。

发现问题时逐条输出并以非 0 退出码结束，可直接用于 CI。`target` 与以点开头的目录（如 `.git`、CI 检出的 `.framework`）不检查。

已有存量问题的工程先生成清单并提交，之后 CI 只拦住新增的问题：

```bash
./scripts/chaos doctor --dir ./mall-order --write-baseline ./mall-order/doctor-baseline.txt
./scripts/chaos doctor --dir ./mall-order --baseline ./mall-order/doctor-baseline.txt
```

清单按“文件 + 问题”计数，不记行号，改动文件的其他位置不受影响。修复存量问题后重新生成清单；清单只应减少。
