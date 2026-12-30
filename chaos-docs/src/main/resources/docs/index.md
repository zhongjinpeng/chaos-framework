# Chaos Framework 文档

新成员从 [5 分钟上手](getting-started.md) 开始；业务项目编码与设计文档统一遵循 [开发规范](standards/development-standards.md)、[服务架构规范](standards/service-architecture-standards.md) 与 [设计文档规范](standards/design-document-standards.md)。

## 一、按场景选型

| 业务场景 | Starter 与 CLI 模板 | 配置模板 | 生产检查清单 | 进一步阅读 |
| --- | --- | --- | --- | --- |
| DDD 业务服务 | `chaos-web-service-starter`（`--template ddd`） | [开发](templates/web-service/application.yml) / [生产](templates/web-service/application-prod.yml) | [业务服务](checklists/web-service.md) | [DDD 开发规范](guides/ddd-development-guide.md) |
| 传统分层服务 | `chaos-web-service-starter`（`--template layered`） | 同上 | [业务服务](checklists/web-service.md) | [分层开发规范](guides/layered-development-guide.md) |
| API 网关 | `chaos-gateway-starter`（`--template gateway`） | [开发](templates/gateway/application.yml) / [生产](templates/gateway/application-prod.yml) | [网关](checklists/gateway.md) | [chaos-gateway](modules/chaos-gateway.md) |
| OAuth2 授权服务器 | `chaos-authorization-starter`（`--template auth-server`） | [开发](templates/auth-server/application.yml) / [生产](templates/auth-server/application-prod.yml) | [授权服务器](checklists/auth-server.md) | [chaos-authorization](modules/chaos-authorization.md) |
| WebFlux 响应式服务 | `chaos-cloud-reactive-starter`（`--template reactive-service`） | — | — | [chaos-web-reactive](modules/chaos-web-reactive.md) |
| MQ 消费 / 定时任务 | `chaos-web-service-starter` + `chaos-mq-starter`（`--template mq-consumer` / `job-worker`） | [addons/mq.yml](templates/addons/mq.yml) | [业务服务](checklists/web-service.md) | [chaos-mq](modules/chaos-mq.md) · [chaos-service](modules/chaos-service.md) |
| 数据库与多租户 | `+ chaos-mybatis-starter` | [addons/mybatis.yml](templates/addons/mybatis.yml) | [业务服务 §5](checklists/web-service.md#5-数据与多租户使用-chaos-mybatis-时) | [多租户指南](guides/multi-tenant-guide.md) |
| 缓存、分布式锁、集群限流 | `+ chaos-redis-starter` | [addons/redis.yml](templates/addons/redis.yml) | — | [缓存 key](capabilities/cache-key.md) · [分布式锁](capabilities/distributed-lock.md) |
| 跨服务调用 | `+ chaos-cloud-starter` | — | — | [跨服务与模块协作](guides/service-and-module-communication.md) · [chaos-http-client](modules/chaos-http-client.md) |
| 状态机、流程、Saga | `+ chaos-process-starter` | [addons/process.yml](templates/addons/process.yml) | — | [流程引擎](capabilities/process-engine.md) |
| 对象存储、Excel | `+ chaos-storage-starter` / `+ chaos-excel-starter` | [addons/storage.yml](templates/addons/storage.yml) | — | [chaos-storage](modules/chaos-storage.md) · [chaos-excel](modules/chaos-excel.md) |
| 对话模型（国产 / 私有化） | `+ chaos-ai-starter` | [addons/ai.yml](templates/addons/ai.yml) | — | [chaos-ai](modules/chaos-ai.md) |

CLI 模板通过 `scripts/chaos create project <name> --template <模板>` 使用，见 [CLI 手册](guides/cli-guide.md)。

## 二、业务项目规范（`standards/`）

- [业务服务架构规范](standards/service-architecture-standards.md)：DDD / 传统分层包结构、依赖方向、读写分离、领域枚举不外泄、装配位置、同服务门面协作、跨服务契约与防腐层、命名后缀，以及对应的 `chaos-test-support` 架构断言。
- [业务项目开发规范](standards/development-standards.md)：依赖、架构风格、包结构、命名、接口、错误码、跨服务调用、事件、事务、多租户、日志、配置、测试、注释、数据访问、魔法值与封装。
- [设计文档规范](standards/design-document-standards.md)：文档类型、存放位置、统一格式、与代码同步及评审要点。
- 设计文档模板（`chaos create project` 自动写入新工程 `docs/`）：[服务设计](standards/templates/service-design.md) · [领域模型](standards/templates/domain-model.md) · [接口](standards/templates/api-design.md) · [数据库](standards/templates/database-design.md) · [事件](standards/templates/event-design.md) · [ADR](standards/templates/adr.md)

## 三、开发指南（`guides/`）

- [5 分钟上手](getting-started.md)
- [CLI 手册](guides/cli-guide.md) · [代码生成器手册](guides/codegen-guide.md)
- [DDD 开发规范](guides/ddd-development-guide.md) · [传统分层开发规范](guides/layered-development-guide.md)
- [跨服务调用与同服务模块协作](guides/service-and-module-communication.md)
- [多租户与数据权限](guides/multi-tenant-guide.md)

## 四、配置、部署与运维

- 配置：[配置模板](templates/README.md) · [配置前缀索引](configuration-index.md) · [配置参考（自动生成）](configuration-reference.md)
- 部署：[Docker 与 Kubernetes 部署](deployment.md) · 生产检查清单：[业务服务](checklists/web-service.md) · [网关](checklists/gateway.md) · [授权服务器](checklists/auth-server.md)
- 运行：[启动诊断、健康检查与常见问题](diagnostics.md) · [异常分层与错误码](exception-reliability.md)

## 五、横切能力（`capabilities/`）

- [访问控制 RBAC + ABAC](capabilities/access-control.md)
- [开放 API 签名与防重放](capabilities/api-signature.md)
- [数据库字段加密](capabilities/field-encryption.md)
- [字典与枚举翻译](capabilities/dictionary.md)
- [异步导入导出任务](capabilities/file-task.md)
- [功能开关与灰度](capabilities/feature-flags.md)
- [消息通知](capabilities/notification.md)
- [服务端推送（SSE）](capabilities/server-push.md)
- [登录日志、操作日志与数据变更](capabilities/audit-log.md)
- [业务单号](capabilities/business-number.md)
- [分布式锁](capabilities/distributed-lock.md)
- [幂等与响应回放](capabilities/idempotency.md)
- [缓存 key 与两级缓存](capabilities/cache-key.md)
- [日志约定](capabilities/logging.md)
- [错误文案国际化](capabilities/i18n.md)
- [治理指标与健康检查](capabilities/metrics.md)
- [状态机、流程引擎与 Saga](capabilities/process-engine.md)

## 六、模块手册（`modules/`）

与仓库 Maven 模块一一对应；单个 starter 只做依赖聚合，统一见 [chaos-starters](modules/chaos-starters.md)。

- 基础：[chaos-core](modules/chaos-core.md) · [chaos-domain](modules/chaos-domain.md)
- 可观测与审计：[chaos-trace](modules/chaos-trace.md) · [chaos-audit](modules/chaos-audit.md)
- Web 与应用：[chaos-web](modules/chaos-web.md) · [chaos-web-reactive](modules/chaos-web-reactive.md) · [chaos-http-client](modules/chaos-http-client.md) · [chaos-service](modules/chaos-service.md) · [chaos-tenant](modules/chaos-tenant.md) · [chaos-process](modules/chaos-process.md)
- 安全：[chaos-security-api](modules/chaos-security-api.md) · [chaos-security](modules/chaos-security.md) · [chaos-authorization](modules/chaos-authorization.md) · [chaos-security-redis](modules/chaos-security-redis.md)
- 网关与云：[chaos-gateway](modules/chaos-gateway.md) · [chaos-cloud](modules/chaos-cloud.md) · [chaos-cloud-nacos](modules/chaos-cloud-nacos.md)
- 数据、消息与文件：[chaos-mybatis](modules/chaos-mybatis.md) · [chaos-redis](modules/chaos-redis.md) · [chaos-mq](modules/chaos-mq.md) · [chaos-storage](modules/chaos-storage.md) · [chaos-excel](modules/chaos-excel.md) · [chaos-ai](modules/chaos-ai.md)
- 装配与脚手架：[chaos-autoconfigure](modules/chaos-autoconfigure.md) · [chaos-starters](modules/chaos-starters.md) · [chaos-boot-parent](modules/chaos-boot-parent.md) · [chaos-archetypes](modules/chaos-archetypes.md) · [chaos-dependencies](modules/chaos-dependencies.md)
- 工具与治理：[chaos-cli](modules/chaos-cli.md) · [chaos-codegen](modules/chaos-codegen.md) · [chaos-benchmarks](modules/chaos-benchmarks.md) · [chaos-test-support](modules/chaos-test-support.md) · [chaos-architecture-tests](modules/chaos-architecture-tests.md) · [chaos-examples](modules/chaos-examples.md) · [chaos-docs](modules/chaos-docs.md)

## 七、框架维护

- [架构与模块边界](architecture.md)：模块树、依赖方向规则、模块职责与粒度决策。
- [测试与 CI](testing-and-ci.md)：测试分层、CI 流水线、集成测试、生成工程验证与示例冒烟。
- [发布治理](release-governance.md)：版本、BOM、API 兼容检查与发布清单。
- [升级指南](upgrade.md)：表结构变更、自定义 SPI 需要覆盖的新方法和升级前要确认的配置。
- [优化路线](optimization-roadmap.md)：未闭环事项与已知设计边界。
- 决策记录（`decisions/`）：[chaos-excel 采用 POI 单引擎](decisions/chaos-excel-poi-engine.md)。
- 统一身份与权限中心由独立仓库 `chaos-iam` 提供。服务、领域模型和网关协议见该仓库的 `docs/README.md`。框架侧的令牌签发能力见 [chaos-authorization](modules/chaos-authorization.md)。
