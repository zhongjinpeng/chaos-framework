# chaos-codegen

## 职责

企业级多模式代码生成引擎（仅用于开发期或 CLI 调用，不污染业务服务运行时依赖）。

核心能力：

- **双元数据输入**：`JdbcSchemaInspector`（直连 MySQL / PostgreSQL / H2 读取表、列、主键与注释）与 `SqlDdlSchemaParser`（零数据库离线解析 `CREATE TABLE` 脚本）。
- **双架构风格完整 CRUD 与二方契约输出**（严格对齐 `DddArchitectureAssertions` 与 `LayeredArchitectureAssertions`）：
  - `ArchitectureStyle.DDD`：聚合根（`domain/model/<聚合>`）、创建领域事件、聚合写仓储（`domain/repository`，无分页）、读端口 `*Queries`（`application/port`，实现在 `infrastructure/persistence/query`）、`*PO`（自动识别审计字段与 `@TableLogic`）、`Mapper` + `Mapper.xml`、转换器、写仓储实现与读端口实现、`Create/UpdateCommand`、`*PageQuery`、`*Result`、`application/service` 下的 `ApplicationService`、`Controller`、`*Request`/`*Response`。
  - `ArchitectureStyle.LAYERED`：传统四层 `*Entity`、`*Mapper` + `Mapper.xml`、`model.dto.*DTO`、`model.query.*PageQuery`、`model.vo.*VO`、`*Service`、`*ServiceImpl`、`*Controller`。
  - `ArtifactKind.API` 与 `ArtifactKind.TEST`：一键输出 `*-api` 模块 `@FeignClient` 契约与离线可运行的 JUnit 5 单元测试（`TEST`）。
- **语义列注解自动识别**：根据列名/注释自动为出参添加 `@Sensitive` 脱敏注解、为加密敏感列生成 `EncryptedStringTypeHandler` / `@BlindIndex` 映射、为字典列绑定 `@Dict`。
- **增量重生成保护区与清单防误覆盖**：`PreserveRegionMerger` 自动保留文件头 `custom-imports` 与类体内 `// @chaos-preserve-start:<id>` … `// @chaos-preserve-end:<id>` 手工代码；`GenerationManifest`（`.chaos-codegen/checksums.properties`）检测保护区外的手工修改并输出 `[CONFLICT]` 拒绝静默覆盖，支持 `--dry-run` 与 Unified Diff 预览。
- **自定义模板覆盖**：支持通过 `--template-dir` 提供 `.tpl` 模板局部替换内置渲染器。

完整用法见 [代码生成器使用与自定义模板手册](../guides/codegen-guide.md)。
