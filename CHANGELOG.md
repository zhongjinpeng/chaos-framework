# Changelog

所有重要变更都记录在这里。版本格式遵循语义化版本：`MAJOR.MINOR.PATCH`。

## 1.0.0 — 2026-12-31

首个发布版本。底座为 Java 21、Spring Boot 4.2、Spring Framework 7.1、Spring Cloud 2026.0、Jackson 3。
上线前的配置核对见 `docs/upgrade.md` 的“生产环境接入清单”；使用过发布前内部构建的项目，按同一文档的对照表改写旧配置键。

### 基础与应用层

- `chaos-core`：统一返回结构与错误码、异常分层、国际化文案、上下文传播、限流与幂等契约、业务单号、字典、特性开关、敏感字段脱敏。
- `chaos-domain`：DDD 领域模型基类、值对象、领域事件与仓储契约。
- `chaos-service`：事务内副作用与领域事件、分布式定时任务、异步文件任务、可靠通知、签名 Webhook。
- `chaos-process`：状态机、流程引擎（内存 / JDBC 存储）与可恢复的 Saga。

### Web 与服务调用

- `chaos-web`、`chaos-web-reactive`：统一响应、参数校验、访问日志、限流、幂等、XSS 防护、SSE 推送。Servlet 与 WebFlux 共用 `chaos.web.*` 配置，行为一致。
- 超过 JavaScript 安全整数范围的 `Long` 默认输出为字符串（`chaos.web.safe-long-serialization`）。
- `chaos-http-client`、`chaos-cloud`：基于 `RestClient` 的服务间调用、Feign、灰度路由、熔断与超时（`chaos.resilience.*`）、服务令牌自动获取与刷新。
- `chaos-gateway`：令牌校验、访问策略、灰度、限流、黑名单、Nacos 动态路由。

### 安全与认证

- `chaos-security`、`chaos-security-api`、`chaos-security-redis`：JWT 与 opaque token 资源服务器、RBAC / ABAC、数据权限、令牌撤销、开放接口签名。
- `chaos-authorization`：
  - 授权类型：用户名密码、短信验证码、邮箱验证码、两步验证（动态口令）、LDAP / 企业微信 / 钉钉外部身份、客户端凭据、刷新令牌；
  - 授权码流程、OIDC 与单点登录（默认关闭）；
  - 会话注册与强制下线、登录失败锁定、认证端点配额、图形验证码；
  - 签名密钥可存 Redis 并加密，支持两阶段轮换。

### 数据、消息与文件

- `chaos-mybatis`：行 / 库 / Schema 三种租户隔离、数据权限、字段加密（密文与列绑定）与盲索引、读写分离、分布式雪花 ID、数据变更追踪。
- `chaos-redis`：分布式锁、两级缓存、延迟队列与死信、布隆过滤器、带类型白名单的 JSON 序列化。
- `chaos-mq`：事务性 Outbox（顺序键、并行派发、运维端点）、消费端 Inbox 与幂等、上下文头签名、Kafka / RocketMQ 适配与死信重放。
- `chaos-storage`：本地、MinIO、OSS 统一端口，支持分片上传、预签名与上传内容嗅探。
- `chaos-excel`：基于 Apache POI 的流式导入导出、模板与错误报告。
- `chaos-tenant`、`chaos-audit`、`chaos-trace`：租户状态准入、结构化审计与操作日志、W3C 链路追踪与指标。

### 智能体

- `chaos-ai`：Claude 与 OpenAI 兼容模型的统一端口，支持回退、按租户配额、脱敏、费用统计、多模态、流式思考过程、结构化输出、提示词版本与灰度、
  知识库（pgvector）、离线评测，以及 MCP 服务端与客户端。写操作类工具可要求用户本人确认。

### 安全默认值

- 所有表默认按租户隔离，不按表名前缀忽略；超级管理员角色默认为 `platform:super-admin`。
- 限流存储故障时默认拒绝；消费端默认不信任无签名消息里的租户与用户。
- 用户与租户请求头只发给内网服务；跨租户查询审计必须显式调用 `findAcrossTenants`。
- 生产环境下，危险开关、明文签名密钥、内存存储等配置会阻止启动，可用 `chaos.production-safety.allowed-unsafe-defaults` 按名称放行。
- 启动时检查已改名或删除的旧配置键，存在即报错并给出新键；`scripts/migrate-config.py` 可批量改写。

### 工具与工程

- `chaos-cli`：创建工程、生成代码与 Kubernetes 清单、`chaos doctor` 合规检查（支持存量问题基线）。
- `chaos-codegen`、`chaos-archetypes`：DDD 与传统分层代码生成，三套项目骨架。
- `chaos-test-support`：DDD 架构断言、Mapper SQL 约定检查、Testcontainers 封装。
- `chaos-tracing`（Python）：与 Java 框架同版本的链路透传包。
- 发布流水线：版本一致性校验、SBOM、依赖漏洞扫描、API 兼容检查（从 1.0.1 起启用）。

### 废弃

- `chaos.authorization.sms.enabled` 没有作用：短信验证码服务始终注册，由客户端的授权类型决定能否使用。
- `ProductionSafety` 中标注 `@Deprecated` 的方法，请改用其 Javadoc 给出的替代方法。
