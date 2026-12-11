# Chaos Archetypes（Maven 工程脚手架）

本目录提供与三大场景 Starter 一一对应的 **3 套 Maven Archetype**（随版本发布，作为项目生成器使用，不进入 `chaos-dependencies` 运行时 BOM）：

| Archetype 模块 | 对应场景 Starter | 适用场景 |
| --- | --- | --- |
| `chaos-archetype-web-service/` | `chaos-web-service-starter` | Servlet 业务微服务（`chaos-boot-parent` + DDD 分层骨架 + 分层 Dockerfile + 离线安全单测） |
| `chaos-archetype-gateway/` | `chaos-gateway-starter` | Spring Cloud Gateway 响应式 API 网关 |
| `chaos-archetype-auth-server/` | `chaos-authorization-starter` | OAuth2 统一认证授权服务器 |

> 如需 `layered`、`reactive-service`、`microservice`、`monolith`、`job-worker`、`mq-consumer`、`multi-tenant` 等全部 **11 套工程模板**（默认生产配置为 JWT + Redis 黑名单），推荐使用 `./scripts/chaos create project <name> --template <type>`。

## 快速生成与验证

```bash
# 使用 Maven Archetype 生成业务服务工程
mvn archetype:generate -B \
  -DarchetypeGroupId=com.chaos \
  -DarchetypeArtifactId=chaos-archetype-web-service \
  -DarchetypeVersion=4.2.0 \
  -DgroupId=com.acme -DartifactId=order-service -Dpackage=com.acme.order

# 仓库内一键生成并验证全部 3 套 Archetype 与 11 套 CLI 模板
scripts/verify-generated-projects.sh
```

## 模板同步治理规则

- `archetype-resources/src/main/resources/application.yml` 与 `application-prod.yml` 必须与 `chaos-docs/src/main/resources/docs/templates/<scenario>/` 完全镜像一致（仅 `spring.application.name` 为 `${artifactId}`），由 `ArchetypeArchitectureTest` 在构建期强制校验。
- 修改默认配置请先改 `chaos-docs` 配置模板并同步到对应 archetype。

## 详细文档

- [chaos-archetypes 模块手册](../chaos-docs/src/main/resources/docs/modules/chaos-archetypes.md)
- [Chaos CLI 使用手册](../chaos-docs/src/main/resources/docs/guides/cli-guide.md)
- [配置模板说明](../chaos-docs/src/main/resources/docs/templates/README.md)
