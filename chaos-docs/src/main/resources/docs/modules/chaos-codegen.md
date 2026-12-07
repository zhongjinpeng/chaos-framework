# chaos-codegen

## 职责

企业级多模式代码生成引擎（仅用于开发期或 CLI 调用，不污染业务服务运行时依赖）。

核心能力：

- **双元数据输入**：`JdbcSchemaInspector`（直连 MySQL / PostgreSQL / H2 读取表、列、主键与注释）与 `SqlDdlSchemaParser`（零数据库离线解析 `CREATE TABLE` 脚本）。
- **双架构风格输出**：
  - `ArchitectureStyle.DDD`：聚合根、仓储端口、持久化对象 `*PO`、双向转换器、仓储实现、`Command` / `Query` / `Result`、`ApplicationService`、`Controller`。
  - `ArchitectureStyle.LAYERED`：传统四层 `Entity`、`Mapper`、`DTO`、`VO`、`Service`、`ServiceImpl`、`Controller`。
- **增量重生成保护区**：`PreserveRegionMerger` 自动保留 `// @chaos-preserve-start:<id>` 与 `// @chaos-preserve-end:<id>` 之间的手工业务代码，支持 `--dry-run` 与 Unified Diff 预览。
- **自定义模板覆盖**：支持通过 `--template-dir` 提供 `.tpl` 模板局部替换内置渲染器。

完整用法见 [代码生成器使用与自定义模板手册](../guides/codegen-guide.md)。
