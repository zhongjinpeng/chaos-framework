# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Chaos is a Java 21 multi-module Maven framework built on Spring Boot 4.2 (Spring Framework 7, Spring Security 7, Jackson 3) and Spring Cloud 2026.0. It provides enterprise building blocks following DDD and Hexagonal Architecture patterns. The base package is `com.chaos.<module>`.

## Build Commands

```bash
# Full unit test suite
./mvnw -B test

# Test a single module (with upstream dependencies)
./mvnw -B -pl chaos-gateway -am test

# Integration tests (classes named *IT.java in src/integration-test/java; needs Docker)
./mvnw -B -Pchaos-integration-test verify

# Coverage report (JaCoCo, target/site/jacoco)
./mvnw -B -Pchaos-coverage verify

# Release governance checks
./mvnw -B -Pchaos-release -Dgpg.skip=true -DskipTests validate

# Confirm the japicmp API gate actually ran (it is silent when skipped); run after a -Pchaos-release verify
scripts/verify-api-compatibility.sh <previous released version>

# Structure governance (CI enforces this)
scripts/verify-structure.sh

# Regenerate the configuration reference after changing @ConfigurationProperties (CI runs --check after compile)
./mvnw -B -DskipTests compile && python3 scripts/generate-configuration-reference.py

# Smoke test the example JWT flow (auth + order + gateway)
scripts/smoke-examples-jwt.sh

# Developer CLI (project scaffolding, code generation from DDL/JDBC, docker/k8s manifests, doctor); builds chaos-cli on first run
scripts/chaos --help

# Deploy the example services to Kubernetes with automatic rollback (also used by .github/workflows/release.yml)
IMAGE_REGISTRY=ghcr.io/<owner> scripts/deploy-k8s.sh deploy <image tag>   # or: scripts/deploy-k8s.sh rollback

# Generate every archetype and CLI project template and run `mvn verify` on each
# (runs `./mvnw install -DskipTests` first, writing to ~/.m2; SKIP_INSTALL=true to skip, ONLY=archetypes|cli to narrow)
scripts/verify-generated-projects.sh
```

When reproducing CI locally, add `-s .mvn/settings-central.xml -gs .mvn/settings-central.xml`.

`.mvn/maven.config` applies `-T 1C`, `-ntp` and `-Drevision=<version>` automatically.

## Versions And Dependency Management

- All POM versions (including `<parent>` versions) are `${revision}`; the value lives in `.mvn/maven.config`. `flatten-maven-plugin` resolves it for installed/deployed POMs.
- `chaos-dependencies/pom.xml` is the single source of truth for dependency versions (Spring Boot, Spring Cloud, third-party libs, every chaos artifact). It has no parent. The root `pom.xml` (`chaos-parent`) uses it as parent and only configures plugins/profiles — do not add `dependencyManagement` to the root POM.
- Do not write `<version>` for chaos modules or BOM-managed libraries in module POMs.
- New published modules must be registered in `chaos-dependencies`; `chaos-architecture-tests` checks the BOM in both directions.
- In `chaos-autoconfigure`, every chaos feature library and third-party framework is `<optional>true</optional>`; each `*-starter` declares `chaos-autoconfigure` plus the feature library and frameworks it needs.
- Modules that contain `@ConfigurationProperties` classes (library modules or `chaos-autoconfigure`) must declare `spring-boot-configuration-processor` as optional.

## Architecture

The module dependency flows top-down. Directory layout (directory name = artifactId unless noted):

- **chaos-dependencies** — Public BOM and version source of truth.
- **chaos-foundation/** — `chaos-core` (request context `RequestContext`/`RequestContextSnapshot`, unified result contracts `ApiResult`/`DefaultApiResult`/`ApiResultJson` and paging `PageQuery`/`PageResult` (`core.result`), error codes `ErrorCode`/`ChaosException`/`BizException`, `ChaosHeaders`, idempotency contracts `core.idempotent` with dev-only in-memory impl in `core.idempotent.support`, `core.lock`, rate limiter SPI + in-memory impl `core.ratelimit`, governance metrics SPI `core.metrics` (`ChaosMetrics`/`ChaosMeterNames`, Micrometer impl lives in `chaos-trace`), framework message bundles `com/chaos/core/i18n/messages/`, trusted-proxy client IP resolution `core.net.ForwardedClientIpResolver`, dictionary SPI `core.dict` (`@Dict`, `DictEnum`, `DictionaryProvider`), feature flags `core.feature` (`FeatureFlags`/`RuleBasedFeatureFlags`), SSE push relay SPI `core.push` (`PushRelay`, dev-only `LocalPushRelay`), data-change recording `core.change` (`@TrackChanges`, `DataChangeRecorder` scope), business numbers `core.number` (`BusinessNumberGenerator`, `SequenceStore`, dev-only `InMemorySequenceStore`)) and `chaos-domain` (DDD tactical building blocks only: `domain.model` `Entity`/`ValueObject`/`AggregateRoot`/`DomainEvent`/`DomainException`, `domain.repository`, `domain.specification`, `domain.event.IntegrationEvent`). Layered (non-DDD) services and `*-api` contracts that only need paging depend on `chaos-core`, not `chaos-domain`. `chaos-core` depends on no chaos module.
- **chaos-process** — Process capability domain: state-machine kernel (`com.chaos.process.statemachine`); process engine `DefaultProcessEngine` holding all flow rules over a `ProcessStore` port (dev-only `support.InMemoryProcessStore`, `jdbc.JdbcProcessStore`) with exclusive gateways (`ProcessCondition` expressions), service tasks, countersign (`MultiInstance`), transfer/delegate, withdraw/cancel/suspend, overdue events, todo/done queries and history, and events in `com.chaos.process.event` published inside the operation transaction; and orchestrated Saga (`com.chaos.process.saga`: `SagaDefinition` beans + `SagaStateRepository`/`JdbcSagaStateRepository` for crash recovery, enabled by `chaos.process.saga.store=jdbc`). Depends only on `chaos-core` plus optional `spring-jdbc` / Jackson. There is no Redis process engine.
- **chaos-trace** — W3C trace context propagation, MDC keys/`MdcSupport` and logback/log4j2 templates (`com.chaos.trace.log`), OpenFeign trace interceptor (`trace.feign`), Micrometer observation filter and `MicrometerChaosMetrics` (`trace.monitor`; micrometer is optional).
- **chaos-audit** — Audit events (`AsyncAuditEventPublisher`, `AuditAttributeSanitizer`, attribute keys `AuditAttributeKeys`), operation logs (`audit.operation`: `@OperationLog`, `OperationLogInterceptor`/`OperationLogAdvisor`; spring-aop/spring-expression optional) and optional JDBC audit persistence, query and retention (`com.chaos.audit.jdbc`: `JdbcAuditEventPublisher`, `JdbcAuditEventRepository`, `AuditRetentionPurger`; `spring-jdbc` optional).
- **chaos-service** — Application-layer utilities: `TransactionExecutor`, `TransactionalSideEffects`, `RetryExecutor`, `DomainEventPublisher`, `TraceContextTaskDecorator`, `SecurityContextPropagation`, distributed scheduled job runner (`com.chaos.service.job.DistributedJobRunner`; `chaos-trace` optional), async import/export tasks (`com.chaos.service.task.FileTaskService`, results in `chaos-storage`, optional dep) JDBC segment counter for business numbers (`com.chaos.service.number.JdbcSequenceStore`), and notifications (`com.chaos.service.notify`: `NotificationService`, mail via optional `JavaMailSender`, signed webhook).
- **chaos-web** — Servlet-layer: unified `Result` response wrapper, `GlobalExceptionHandler`, `TraceFilter`, `XssFilter`, `RateLimitInterceptor` (`ANNOTATION_ONLY` default), `IdempotentInterceptor`, `IdempotentResponseReplayFilter`, error message i18n (`web.i18n`), `@Dict` label Jackson module + optional `/api/dicts/items` (`web.dict`), SSE push (`web.push`: `PushService`, `SseConnectionRegistry`, `/api/push/tickets`, `/api/push/connect`). Requires `chaos-trace` (compile scope).
- **chaos-web-reactive** — WebFlux reactive business stack: `ReactiveResultHandler`, `ReactiveGlobalExceptionHandler`, `ReactiveTraceWebFilter` (Reactor Context + SLF4J MDC bridge), `ReactiveAccessLogWebFilter`, `ReactiveBearerAuthenticationWebFilter` (JWT/Opaque + revocation), non-blocking rate limit & idempotency (incl. Redisson adapter), and `@LoadBalanced WebClient` trace/resilience/unwrapping support.
- **chaos-http-client** — Inter-service HTTP (`ServiceHttpClient`/`ServiceHttpClients`) and OpenFeign adapters (`ChaosFeignResultDecoder`, `ChaosFeignErrorDecoder`, `ServiceTokenFeignInterceptor`).
- **chaos-tenant** — Multi-tenancy: `TenantContext`, `TenantAccessValidator`, isolation modes, servlet adapter `tenant.servlet`.
- **chaos-security/** — `chaos-security-api` (Spring-free contracts: `LoginUser`, `LoginUserProvider`, `ChaosJwtClaims`, `JwtRevocationService`/`JwtTokenIds`, RBAC/ABAC model in `security.api.access` — policies, attribute operators, `AccessPolicyFactory`, `AuthorizationManagerBuilder`, policy sources/caching and the config-binding POJOs shared with the gateway, `DataScopeContext`, open-API signing `security.api.signature`), `chaos-security` (servlet JWT/opaque-token resource server, `ApiSignatureFilter`, `@Permission`/`@RequireAccess`/data-scope aspects, SpEL attribute evaluation, environment contributors), `chaos-authorization` (OAuth2 authorization server extensions, incl. two-step login `authorization.mfa` and external identity login `authorization.external` for LDAP / WeCom / DingTalk; account binding and TOTP secrets belong to the business service) and `chaos-security-redis` (the single Redis JWT blacklist implementation, the Redis ABAC policy source, plus Redis authorization-server stores and `RedisNonceStore` for API signature replay protection). Gateway, MyBatis and Redis modules depend only on `chaos-security-api`.
- **chaos-gateway** — Spring Cloud Gateway filters for JWT auth, coarse-grained RBAC/ABAC access control, tenant routing, rate limiting, blacklist, gray-tag, access logging (requires `chaos-trace`), and optional Nacos dynamic routes (`com.chaos.gateway.nacos`, `nacos-client` optional).
- **chaos-data/** — data access: `chaos-mybatis` (MyBatis-Plus: tenant line, data scope, audit fill with `Clock`, optimistic lock, `SnowflakeIdGenerator`, field encryption `mybatis.crypto` (`FieldEncryptor`, `EncryptedStringTypeHandler`), read-write splitting via `chaos.mybatis.read-write` + `RoundRobinDataSource`, field-level change capture `mybatis.change.DataChangeInterceptor`) and `chaos-redis` (Redisson: `DistributedLock` and `IdempotentRepository` implementations, rate limiter, bloom filter, delay queue, Caffeine L1 + Redis L2 `TwoLevelCacheManager` & `CacheAsideTemplate`, cache key strategy `redis.key.CacheKeyStrategy`, SSE push relay `redis.push.RedisPushRelay`, business-number counter `redis.number.RedisSequenceStore`, typed JSON key-value `redis.json.RedisJsonOperations` (no key prefix by default; `withKeyPrefix` for service-internal keys)).
- **chaos-excel** — Apache POI XLSX import/export, templates and error reports, plus `FileSignatures`/`OfficeDocuments` safety guards. Spring-free; HTTP download composes with `chaos-web` `AttachmentResponses`.
- **chaos-mq** — Reliable messaging with outbox pattern: abstractions, outbox health (`mq.reliable.actuate`), consumer side (`mq.consumer.ReliableMessageConsumerFactory`, configured by `chaos.mq.consumer.*`), and optional Kafka (`mq.kafka`, incl. `KafkaMessageConsumerAdapter`), RocketMQ (`mq.rocketmq`, incl. `RocketMqMessageConsumerAdapter`), and JDBC outbox (`mq.jdbc`) adapters. Consumer inbox (`mq.inbox.InboxTemplate`, `mq.jdbc.JdbcInboxRepository`) records the message in the business transaction; opt-in via `chaos.mq.consumer.inbox.enabled`.
- **chaos-storage** — Object storage port (`ObjectStorageClient`, package `com.chaos.storage`), local storage, and optional MinIO/OSS adapters (`com.chaos.storage.minio`, `com.chaos.storage.oss`).
- **chaos-ai** — Vendor-neutral chat model port (`com.chaos.ai`: `ChatModel`, `ChatModels` lookup by logical name, `ChatRequest`/`ChatResponse`, streaming `ChatStreamListener`/`ChatStreamHandle`, tool calls, `ModelCapabilities` checked before sending, `AiException`/`AiErrorCode` with `retryable()`) the OpenAI-compatible adapter `ai.openai.OpenAiCompatibleChatModel` (JDK `HttpClient` + Jackson 3, no vendor SDK) covering domestic models (Qwen, DeepSeek, GLM, Kimi, Doubao) and private deployments (vLLM, Ollama, Xinference), and the Claude adapter `ai.anthropic.AnthropicChatModel` (official `anthropic-java`, optional dependency; replays thinking blocks via `ProviderPayload`). Decorators in `ai.support`: `FallbackChatModel`, `QuotaChatModel`/`TokenQuota` (`TokenUsageStore`, Redis impl in `ai.redis`), `MaskingChatModel`/`RegexTextMasker`, `ObservedChatModel`/`AiCallListener` (Micrometer in `ai.micrometer`, audit in `ai.audit`). Assistant layer: `ai.assistant.ChatAssistant`/`ChatAssistants` (history, tool loop, `confirm` for `@AiTool(confirm = true)`, streaming via `AssistantListener`), `ai.tool` (`@AiTool`, `MethodToolCallback`, lazy `ToolRegistry`), `ai.memory.ChatMemory` (`InMemoryChatMemory`, `ai.redis.RedisChatMemory`); SSE adapters live in `chaos-web` (`web.ai.AssistantSse`) and `chaos-web-reactive` (`web.reactive.ai.AssistantFlux`), both with chaos-ai optional. Since 4.4.0: structured output `ai.structured.StructuredChat`; versioned prompts `ai.prompt`; `ai.evaluation`; `ai.embedding` + `ai.rag` (`KnowledgeBases`, tenant and reader filtering inside the store query, `ai.jdbc.PgVectorStore`); `ai.mcp` (`McpToolServer`, `McpRemoteTools`; optional MCP SDK), with `ToolConfirmations` for `confirm` tools called outside an assistant. Contract module: no Spring imports outside the adapter packages (`ai.jdbc`, `ai.mcp`, `ai.redis`, ...). Wired by `autoconfigure.ai` (`ChaosChatModelsFactory`, `AiToolBeans`) from `chaos.ai.providers.*` / `chaos.ai.models.*` / `chaos.ai.quota.*` / `chaos.ai.assistants.*` / `chaos.ai.memory.*`.
- **chaos-autoconfigure**, **chaos-starters/** — see below.
- **chaos-test-support** — Published test fixtures for business projects (`com.chaos.test`): `@WithChaosContext`/`ChaosTestContext`, `TestLoginUsers`/`ChaosSecurityTestSupport`/`ChaosMockMvcSecurity`, `InMemoryRedisTemplates`, `ChaosContainers`, `DddArchitectureAssertions`, `LayeredArchitectureAssertions`, `ProductionSafetyTestSupport`. All framework deps optional; may only be depended on in `test` scope. Reuse it in framework tests instead of copying helpers.
- **chaos-architecture-tests** — Repository-level POM/source architecture governance tests (`LayerBoundaryArchitectureTest`, `DependencyDirectionArchitectureTest`, `ArchetypeArchitectureTest`, `ProjectModel`; ArchUnit bytecode checks live in `chaos-autoconfigure`'s `ArchitectureRulesArchUnitTest`); not published.
- **chaos-codegen** — Spring-free code generator (`com.chaos.codegen`): table models from SQL DDL (`SqlDdlSchemaParser`) or JDBC metadata (`JdbcSchemaInspector`), DDD or LAYERED output (`ArchitectureStyle`), custom template directory, `PreserveRegionMerger` keeps hand-written regions, `OverwritePolicy` and diff/dry-run. Tooling only: runtime modules must never depend on it.
- **chaos-cli** — Developer CLI (`com.chaos.cli.ChaosCli`, launched by `scripts/chaos`): `create project|service|module` (11 `ProjectTemplateType` templates incl. `reactive-service`), `generate` (delegates to `chaos-codegen`, plus `docker`/`k8s` manifests), `doctor`. Depends only on `chaos-codegen`.
- **chaos-benchmarks** — Hot-path micro-benchmarks (`ChaosFrameworkBenchmarkSuite`, in-house `MicroBenchmarkRunner`); not published, not in the BOM.
- **deploy/k8s** — Reference Kubernetes manifests for the 5 example services (namespace, configmap, secret, deployments with split internal management port `9090`, ingress, NetworkPolicy, ServiceMonitor). **deploy/observability** — Grafana overview dashboard and Prometheus alert rules built on `ChaosMeterNames`.
- **chaos-python/chaos-tracing** — Standalone pip package (`py.typed`, W3C trace context & structured `baggage` API, ASGI/WSGI middleware, optional `[grpc]` server/client interceptors `GrpcServerTraceInterceptor` / `GrpcClientTraceInterceptor`) for Python services; tested by the CI `python` job (ruff + mypy strict + pytest), not part of the Maven build. Its version must equal the Maven `revision`; `scripts/check-python-version.py` enforces this.

There are no `chaos-lock`, `chaos-idempotent`, `chaos-cache`, `chaos-feign`, `chaos-nacos`, `chaos-log`, `chaos-iam`, `chaos-common`, `chaos-file`, `chaos-transaction`, `chaos-storage-document` or `chaos-monitor` modules. The OpenFeign trace interceptor lives in `chaos-trace` (`trace.feign`), HTTP/Feign Result decoders live in `chaos-http-client` and are registered by `chaos-autoconfigure` (`autoconfigure.cloud`); Nacos discovery/config conventions live in `autoconfigure.cloud.nacos`.

### Dependency Direction Rules

Enforced by `DependencyDirectionArchitectureTest` / `LayerBoundaryArchitectureTest` (see `chaos-docs/.../architecture.md` §1.1):

1. `chaos-core` depends on no chaos module and no Spring Web/Servlet/Security.
2. `chaos-security-api` depends only on `chaos-core` and imports nothing from `org.springframework`.
3. `chaos-gateway`, `chaos-mybatis`, `chaos-redis` may use `chaos-security-api` only — never `chaos-security`, `chaos-authorization` or `chaos-security-redis`.
4. `chaos-redis` contains no security concepts; Redis security implementations belong in `chaos-security-redis`.
5. `@AutoConfiguration` lives only in `chaos-autoconfigure`, which holds wiring only (no Filter/Interceptor/Repository/Service/Store/Registry implementations).
6. Starters have no Java code and never depend on examples, `chaos-test-support` or `chaos-architecture-tests`.
7. Only starters depend on `chaos-autoconfigure`.
8. `chaos-test-support` is only used in `test` scope.
9. Every module's packages live under its own base package `com.chaos.<module>`; register the base package of any new module in `DependencyDirectionArchitectureTest.BASE_PACKAGES`.
10. Scenario starter `chaos-web-service-starter` aggregates capability starters only; capability starters never depend on scenario starters.
11. Framework-owned tables use `spring-jdbc`; only `chaos-mybatis` (and `autoconfigure.mybatis`) may import MyBatis. New JDBC stores must be registered in `LayerBoundaryArchitectureTest`, validate configurable table names with `core.sql.SqlIdentifiers`, and handle tenant checks themselves (see architecture.md §7).

### Auto-configuration And Starter Pattern

- **chaos-autoconfigure** — the single auto-configuration module (like `spring-boot-autoconfigure`). One package per feature: `com.chaos.autoconfigure.<feature>` (`web`, `web.reactive`, `service`, `tenant`, `audit`, `audit.jdbc`, `security`, `security.redis`, `authorization`, `gateway`, `gateway.nacos`, `cloud`, `cloud.loadbalancer`, `cloud.nacos`, `ai`, `excel`, `feature`, `job`, `metrics`, `mq`, `number`, `mybatis`, `process`, `redis`, `storage`, `time`, `diagnostics`) plus `support` (`ProductionSafety`, `ProductionSafetyEnforcer`, `@UnsafeForProduction`, `PeriodicTaskLifecycle`). Framework background jobs (saga recovery, process overdue scan, audit retention) are `chaos-core` `PeriodicTask`s wrapped in `PeriodicTaskLifecycle`; they take an optional `DistributedLock` so only one instance runs each round — do not add new hand-rolled executors. No classes in the root package. One `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`; do not use `spring.factories`.
- Every `@AutoConfiguration` must be guarded with class-level `@ConditionalOnClass` for its feature library and frameworks. `@Bean` method signatures (including `ObjectProvider<T>` generics) must not reference optional types: put such beans in nested `@Configuration` classes with their own `@ConditionalOnClass`, or route through a helper class only called when the types are present (see `AuthorizationRedisStores`). Servlet-only / reactive-only configurations declare `@ConditionalOnWebApplication`. `OptionalDependencyIsolationTest` physically removes jars and boots all auto-configurations — keep it green.
- `chaos-starters/chaos-<feature>-starter` — dependency-only POMs: `chaos-autoconfigure` + feature library + frameworks. Starters must not contain Java source. Library modules and examples must not depend on `chaos-autoconfigure` directly.

Starters come in two layers:
- **Scenario starters** (pick one per application): `chaos-web-service-starter` (servlet business service = web + security + tenant + audit + observability + application starters), `chaos-gateway-starter` (API gateway), `chaos-authorization-starter` (authorization server = authorization + Actuator/Prometheus).
- **Capability starters** (add as needed): `ai`, `application`, `audit`, `cloud`, `cloud-nacos`, `cloud-reactive`, `excel`, `mq`, `mybatis`, `observability` (chaos-trace + Actuator + Prometheus registry), `process`, `redis`, `security`, `storage`, `tenant`, `web`.

`chaos-boot-parent` is the recommended parent for applications (inherits `chaos-dependencies`; Java 21, `-parameters`, surefire/failsafe, spring-boot `repackage` in pluginManagement). It must not inherit `chaos-parent` or carry framework release governance plugins.

### Configuration Usability

- Property descriptions come from field Javadoc on `@ConfigurationProperties` classes; value hints and Environment-only properties (e.g. `chaos.production-safety.*`) go in `src/main/resources/META-INF/additional-spring-configuration-metadata.json` of the module that owns the property.
- Downstream-project standards live in `chaos-docs/.../docs/standards/` (`development-standards.md`, `design-document-standards.md`). The design-doc templates in `standards/templates/` are the single source: `chaos-cli` packages that directory as resources and `chaos create project` writes them into `docs/`. Edit the templates there, never inside `chaos-cli`.
- `chaos-docs/.../docs/configuration-reference.md` is generated by `scripts/generate-configuration-reference.py`; never edit it by hand.
- `chaos-docs/.../docs/templates/**/*.yml` are copy-paste config templates validated by `ConfigurationTemplatesTest` (keys must exist in metadata and bind to properties classes); keep scenario dev templates at ≤ 10 `chaos.*` keys.
- Startup diagnostics (`com.chaos.autoconfigure.diagnostics`): the concise startup report and `/actuator/health` `chaosRuntime` component read `ChaosFeatureCatalog`; register every new auto-configuration there (`ChaosBuiltInDiagnosticRulesTest` checks). Custom checks implement `ChaosDiagnosticRule`.
- Configuration/startup errors thrown by framework code should be `ChaosDiagnosticException` (chaos-core) with a `ChaosDiagnostic` of problem / causes / fixes naming concrete starters or properties. `FailureAnalyzer` is not used because it requires `spring.factories`. See `docs/diagnostics.md`.

### Archetypes

`chaos-archetypes/` holds one Maven archetype per scenario starter (`chaos-archetype-web-service`, `-gateway`, `-auth-server`); not in the BOM.
- Generated projects use `chaos-boot-parent` with `${chaosVersion}` (defaults to the archetype's own version via `@project.version@` filtering of `archetype-metadata.xml` only).
- `application.yml` / `application-prod.yml` in `archetype-resources` must mirror `chaos-docs/.../docs/templates/<scenario>/` (only `spring.application.name` differs); change the docs template first. `ArchetypeArchitectureTest` enforces this.
- `archetype-resources` files are Velocity templates: no `##` and no `${...}` other than archetype variables in filtered files (use `Environment` instead of `@Value("${...}")`); files needing them (`application-prod.yml`, `README.md`) are `filtered="false"`.
- Architecture tests and `ProjectModel` skip `archetype-resources/` POMs.

### Example Services

`chaos-examples/` contains runnable services demonstrating the framework (not published):
- `example-gateway` — API gateway
- `example-auth-server` — OAuth2 authorization server
- `example-order` — Multi-module order microservice (`order-api` public OpenFeign & DTO contract + `order-server` DDD implementation)
- `example-mall` — DDD mall service (`mall-server` organized into `inventory`, `promotion`, `checkout` top-level business packages) demonstrating intra-service Facade/DomainEvent collaboration and inter-service calls to `order-api`
- `example-crm` — Multi-module LAYERED 4-tier CRM service (`crm-api` public contract + `crm-server` organized into `customer`, `points`, `ticket` top-level business packages) demonstrating intra-service `Service` local transaction sharing, `REQUIRES_NEW` event listeners, and inter-service calls to `order-api`

## Conventions

- Java 21, UTF-8, 4-space indent.
- Class naming by role: `*Properties`, `*Filter`, `*Service`, `*Repository`, `*Provider`, `*AutoConfiguration`.
- No `package-info.java` files (CI rejects them).
- No `spring.factories` (CI rejects them).
- No `TODO`, `FIXME`, `System.out`, or `printStackTrace` in committed code or config (CI rejects them; Markdown docs are not scanned).
- Unit tests: `*Test.java` in `src/test/java`. Integration tests: `*IT.java` in `src/integration-test/java` (Testcontainers is only allowed there).
- Production safety: in production mode (profiles `prod`, `production`, `prd` by default, or `chaos.production-safety.production-mode=true`) unsafe defaults such as `InMemoryRateLimiter`, `InMemoryIdempotentRepository`, `NoopJwtRevocationService` are rejected at startup — provide Redis-backed implementations. Escape hatches: `chaos.production-safety.fail-fast=false` (warn only) or `chaos.production-safety.allow-unsafe-defaults=true`; per-item allowances go in `chaos.production-safety.allowed-unsafe-defaults` (kebab-case names printed in the violation message); the authorization server reads the same keys.
