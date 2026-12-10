# 配置模板

按“要搭什么服务”选择场景模板，按“还需要什么能力”追加能力模板。每个模板都经过 `ConfigurationTemplatesTest`
校验（配置项必须真实存在、值必须能绑定到属性类），不会随代码演进而失效。

| 我要搭建 | 引入的 starter | 开发模板 | 生产模板 |
| --- | --- | --- | --- |
| Servlet 业务服务 | `chaos-web-service-starter` | [web-service/application.yml](web-service/application.yml) | [web-service/application-prod.yml](web-service/application-prod.yml) |
| API 网关 | `chaos-gateway-starter` | [gateway/application.yml](gateway/application.yml) | [gateway/application-prod.yml](gateway/application-prod.yml) |
| OAuth2 授权服务器 | `chaos-authorization-starter` | [auth-server/application.yml](auth-server/application.yml) | [auth-server/application-prod.yml](auth-server/application-prod.yml) |

| 追加能力 | 引入的 starter | 模板 |
| --- | --- | --- |
| 数据库（MyBatis-Plus、多租户、分页） | `chaos-mybatis-starter` | [addons/mybatis.yml](addons/mybatis.yml) |
| Redis（集群限流、幂等、分布式锁、token 黑名单） | `chaos-redis-starter` | [addons/redis.yml](addons/redis.yml) |
| 可靠消息（outbox + Kafka / RocketMQ） | `chaos-mq-starter` | [addons/mq.yml](addons/mq.yml) |
| 状态机、流程引擎与 Saga | `chaos-process-starter` | [addons/process.yml](addons/process.yml) |
| 对象存储（MinIO / OSS） | `chaos-storage-starter` | [addons/storage.yml](addons/storage.yml) |
| 对话模型（国产 / 私有化） | `chaos-ai-starter` | [addons/ai.yml](addons/ai.yml) |
| 访问控制（角色继承、权限通配、ABAC 策略） | `chaos-security-starter`（已含） | [addons/access-control.yml](addons/access-control.yml) |
| 网关粗粒度鉴权（按路由要求权限） | `chaos-gateway-starter`（已含） | [addons/gateway-access-control.yml](addons/gateway-access-control.yml) |
| 链路与指标导出（OTLP） | `chaos-observability-starter` + OTel 依赖（见模板注释） | [addons/observability.yml](addons/observability.yml) |

## 使用方式

用 archetype 生成项目时（见 [chaos-archetypes](../modules/chaos-archetypes.md)），场景模板已经复制到生成项目中，无需手工操作。

1. 开发模板复制为 `src/main/resources/application.yml`，生产模板复制为 `application-prod.yml`。
2. 生产模板中的 `${...}` 从环境变量、Secret 或配置中心注入，不要把真实值写进仓库。
3. 生产模板顶部注释列出了“生产前置依赖”（通常是 `chaos-redis-starter`）。缺少时，生产安全检查会在启动时直接报出缺什么。

## 设计约定

- **开发模板只写必须改的配置**：`chaos.*` 配置项不超过 10 个，其余全部依赖默认值（由测试约束）。
- **生产模板只写生产必须 / 强烈建议的配置**：每一项都附带“为什么”。
- **两种标准生产令牌体制**：
  - **默认推荐（CLI 11 套模板默认生成）**：**JWT 自包含令牌 + Redis JWT 黑名单撤销**——授权服务器配置 `chaos.authorization.token.type=jwt` + `chaos.authorization.jwk.store-type=redis`（共享 JWK 热轮换）及 JDBC 客户端/授权存储，网关与各微服务使用本地 JWT 验签并共享 `chaos-security-redis` 黑名单，兼顾无远程内省开销与注销/互踢实时生效。
  - **集中式即时撤销备选方案（本目录 `application-prod.yml` 与 Maven Archetype 示例）**：使用 **Redis 引用令牌（Opaque Token）**——授权服务器 `chaos.authorization.token.type=redis`，网关与业务服务 `token.type=opaque`（配合短期本地内省缓存）。
- **生产环境监控暴露统一采用独立管理端口**：生产部署统一拆分 `management.server.port: 9090`（不经外部 Ingress 暴露），供 K8s 三态探针与 Prometheus `ServiceMonitor` 在集群内部抓取；主业务端口与授权中心默认仅开放 `/actuator/health/**`，不开放 `/actuator/prometheus`。
- 模板中类型化配置（Duration、数字、布尔值）不要写成无默认值的占位符，否则无法通过模板校验。

全部配置项见 [Configuration Reference](../configuration-reference.md)，按领域整理的关键配置与风险提示见 [Configuration Index](../configuration-index.md)。
