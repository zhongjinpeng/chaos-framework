# Chaos Framework

基于 **Java 21、Spring Boot 3.5.16、Spring Cloud 2025.0.3、Spring Cloud Alibaba 2025.0.0.0** 的企业级微服务开发基础平台，融合 **DDD 领域驱动设计、整洁/六边形架构、按需轻量 CQRS、可靠事件 Outbox、Saga 编排与 SPI 插件化扩展体系**，提供统一安全、数据治理、云原生部署与开发者效率工具链（CLI + 代码生成器 + 11 套标准工程模板）。

## 我要……

| 我要搭建 | 引入 Starter | CLI 一键生成 / Maven Archetype |
| --- | --- | --- |
| DDD 业务微服务 | `chaos-web-service-starter` | `./scripts/chaos create project <name> --template ddd` / `chaos-archetype-web-service` |
| 传统分层 CRUD 服务 | `chaos-web-service-starter` | `./scripts/chaos create project <name> --template layered` |
| 多模块微服务（`-api` 契约 + `-service`） | `chaos-web-service-starter` | `./scripts/chaos create project <name> --template microservice` |
| API 流量网关 | `chaos-gateway-starter` | `./scripts/chaos create project <name> --template gateway` / `chaos-archetype-gateway` |
| OAuth2 统一授权中心 | `chaos-authorization-starter` | `./scripts/chaos create project <name> --template auth-server` / `chaos-archetype-auth-server` |
| 定时任务 / MQ 消费服务 | `chaos-web-service-starter`（`mq-consumer` 另加 `chaos-mq-starter`） | `./scripts/chaos create project <name> --template job-worker \| mq-consumer` |
| 模块化单体 / 多租户服务 | `chaos-web-service-starter` | `./scripts/chaos create project <name> --template monolith \| multi-tenant` |
| WebFlux 响应式服务 | `chaos-cloud-reactive-starter` | `./scripts/chaos create project <name> --template reactive-service` |

按需追加能力 starter：`chaos-mybatis-starter`（数据库、多租户、数据权限、动态多数据源、慢 SQL 监控）、`chaos-redis-starter`（生产必需：集群限流、幂等、安全 JSON 两级缓存、分布式锁）、`chaos-mq-starter`（可靠消息与 JDBC outbox）、`chaos-process-starter`（状态机、分布式流程引擎与 Saga 编排）、`chaos-storage-starter`（Local / MinIO / OSS）、`chaos-excel-starter`（流式 Excel 与 ZIP 炸弹防护）、`chaos-cloud-starter`（池化 HTTP 客户端、OpenFeign 解包与熔断舱壁）、`chaos-cloud-nacos-starter`、`chaos-tenant-starter`、`chaos-audit-starter`、`chaos-observability-starter`。

## 统一规范

业务项目按 [业务项目开发规范](chaos-docs/src/main/resources/docs/standards/development-standards.md) 编码，按 [设计文档规范](chaos-docs/src/main/resources/docs/standards/design-document-standards.md) 输出设计文档；`chaos create project` 生成的工程已附带全部文档模板。

## 快速开始

### 方式一：使用 Chaos CLI（推荐）

```bash
# 1. 查看 CLI 版本与支持的 11 套项目模板
./scripts/chaos --help

# 2. 创建 DDD 微服务工程（生成到 ./order-service）
./scripts/chaos create project order-service --template ddd --group-id com.acme --package com.acme.order

# 3. 基于 SQL DDL 或数据库元数据生成 DDD / 分层代码（支持 --dry-run --diff 预览，已手工修改的文件输出 CONFLICT 不覆盖）
./scripts/chaos generate crud --sql ./schema.sql --package com.acme.order --style ddd --output ./order-service

# 4. 工程合规与生产安全体检、生成 Kubernetes 部署清单
./scripts/chaos doctor --dir ./order-service
./scripts/chaos generate k8s --name order-service --port 8081 --output ./order-service
```

### 方式二：使用 Maven Archetype

```bash
mvn archetype:generate -B \
  -DarchetypeGroupId=com.chaos \
  -DarchetypeArtifactId=chaos-archetype-web-service \
  -DarchetypeVersion=1.0.0 \
  -DgroupId=com.acme -DartifactId=order-service -Dpackage=com.acme.order
```

> 五大示例服务（`example-auth-server`、`example-gateway`、`example-order` DDD 订单、`example-mall` DDD 商城与 Saga 结算、`example-crm` 传统分层客户/流程审批/字段加密/字典/单号）联调可直接使用 [chaos-examples/docker-compose.yml](chaos-examples/docker-compose.yml) 启动 Redis 7.4、MySQL 8.4、Nacos 2.4.3 与 Kafka 3.9.0；Kubernetes 生产部署清单位于 [deploy/k8s/](deploy/k8s/)（统一拆分内部管理端口 `9090` 承载探针与 Prometheus 指标抓取）。完整步骤见 [chaos-examples](chaos-docs/src/main/resources/docs/modules/chaos-examples.md) 与 [5 分钟上手](chaos-docs/src/main/resources/docs/getting-started.md)。

## 企业级文档中心

全部项目文档均随源码沉淀在 [`chaos-docs/src/main/resources/docs/`](chaos-docs/src/main/resources/docs/index.md) 目录下：

| 分类 | 文档 |
| --- | --- |
| **导航** | [docs/index.md](chaos-docs/src/main/resources/docs/index.md)（场景选型表与全部文档索引） |
| **业务项目规范** | [开发规范](chaos-docs/src/main/resources/docs/standards/development-standards.md) · [设计文档规范](chaos-docs/src/main/resources/docs/standards/design-document-standards.md) |
| **开发指南** | [5 分钟上手](chaos-docs/src/main/resources/docs/getting-started.md) · [DDD 开发规范](chaos-docs/src/main/resources/docs/guides/ddd-development-guide.md) · [传统分层开发规范](chaos-docs/src/main/resources/docs/guides/layered-development-guide.md) · [跨服务与模块协作](chaos-docs/src/main/resources/docs/guides/service-and-module-communication.md) · [多租户](chaos-docs/src/main/resources/docs/guides/multi-tenant-guide.md) |
| **工具** | [CLI 手册](chaos-docs/src/main/resources/docs/guides/cli-guide.md) · [代码生成器手册](chaos-docs/src/main/resources/docs/guides/codegen-guide.md) |
| **配置与部署** | [Starter 选型](chaos-docs/src/main/resources/docs/modules/chaos-starters.md) · [配置模板](chaos-docs/src/main/resources/docs/templates/README.md) · [配置参考](chaos-docs/src/main/resources/docs/configuration-reference.md) · [部署](chaos-docs/src/main/resources/docs/deployment.md) · [生产检查清单](chaos-docs/src/main/resources/docs/checklists/web-service.md) |
| **运行与排障** | [启动诊断与常见问题](chaos-docs/src/main/resources/docs/diagnostics.md) · [异常分层与错误码](chaos-docs/src/main/resources/docs/exception-reliability.md) |
| **框架维护** | [架构](chaos-docs/src/main/resources/docs/architecture.md) · [测试与 CI](chaos-docs/src/main/resources/docs/testing-and-ci.md) · [发布治理](chaos-docs/src/main/resources/docs/release-governance.md) · [优化路线](chaos-docs/src/main/resources/docs/optimization-roadmap.md) · [CHANGELOG](CHANGELOG.md) |

## 构建与质量门禁

```bash
./mvnw -B test                                              # 全量单元测试（含架构与 @author Michael 注释门禁）
./mvnw -B -pl chaos-benchmarks -am test                     # 运行核心热路径微基准压测
./mvnw -B -Pchaos-integration-test verify                   # 集成测试（需要 Docker）
scripts/verify-structure.sh                                 # 结构治理检查
python3 scripts/generate-configuration-reference.py --check # 配置参考文档一致性校验
scripts/verify-generated-projects.sh                        # 生成 3 套 archetype 与 11 套 CLI 模板工程并验证
scripts/smoke-examples-jwt.sh                               # 示例核心链路（auth + gateway + order）JWT 冒烟验证
```

仓库结构、模块职责与贡献约定见 [architecture.md](chaos-docs/src/main/resources/docs/architecture.md)、[CLAUDE.md](CLAUDE.md) 与 [AGENTS.md](AGENTS.md)。
