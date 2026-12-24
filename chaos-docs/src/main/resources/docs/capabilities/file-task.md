# 异步导入导出任务

大批量导出、导入不在请求线程里同步执行（容易超时、占满连接池）：提交后立即返回任务 ID，后台执行，结果文件存入对象存储，
前端轮询任务状态后下载。

## 组成（chaos-service，包 `com.chaos.service.task`）

| 类型 | 说明 |
| --- | --- |
| `FileTaskService` | 提交导出 / 导入任务、查询任务、下载结果；有界线程池，提交时的租户、用户、trace 在后台线程中恢复 |
| `ExcelFileTaskHelper` | `@Beta`，结合 `chaos-excel` 的高层异步导入导出助手（支持一次性导出、流式分批导出及带 `.xlsx` 错误报告回传的异步导入） |
| `FileTaskJob` / `FileTaskContext` | 业务逻辑：读上传文件 `input()`、写结果文件 `output()`、上报进度 `progress()`、结果说明 `message()` |
| `FileTaskRepository` | 任务存储：`InMemoryFileTaskRepository`（仅开发）、`JdbcFileTaskRepository`（`chaos_file_task` 表） |
| `FileTasksEndpoint` | 可选 Actuator 运维端点 `/actuator/chaosFileTasks`（默认关闭，仅在内部管理端口 `9090` 暴露） |

依赖 `chaos-storage-starter` 提供的 `ObjectStorageClient`（MinIO / OSS / 本地开发）。

## 配置

```yaml
chaos:
  service:
    file-task:
      bucket: file-tasks         # 配置后启用
      store: jdbc                # memory（仅开发）| jdbc
      concurrency: 2             # 同时执行的任务数
      queue-capacity: 100        # 排队上限，满了拒绝提交（FILE_TASK_RATE_LIMITED，429）
      max-import-bytes: 20971520 # ExcelFileTaskHelper 异步导入单文件上限（默认 20 MiB）
      stale-after: 30m           # 超过该时间未更新心跳的 RUNNING 任务标记为失败
      pending-stale-after: 2h    # 长时间滞留未消费的 PENDING 僵尸任务标记为失败
      retention: 7d              # 定期清理超过保留期的终态任务记录及对象存储结果文件
      ops-endpoint:
        enabled: false           # 按需在内部管理端口 9090 开启 /actuator/chaosFileTasks
```

`store: jdbc` 前按方言执行 `chaos-service` 中的 `db/chaos-file-task-schema-{mysql,postgresql,h2}.sql`。

## 使用

### 方式一：结合 `chaos-excel` 使用 `ExcelFileTaskHelper`（推荐）

引入 `chaos-excel-starter` 后框架自动注册 `ExcelFileTaskHelper`，免去手工暂存文件、统计行数与写出错误报告的样板代码：

```java
// 1. 异步导出（大数据量可用 submitBatchExport 流式分批写出）
@PostMapping("/export")
public FileTaskResponse export(@RequestBody @Valid OrderExportQuery query) {
    FileTask task = excelFileTaskHelper.submitExport(
            "order-export", "订单.xlsx", OrderExportRow.class,
            () -> orderQueryService.listForExport(query)); // 后台线程自动恢复租户与用户上下文
    return new FileTaskResponse(task.taskId());
}

// 2. 异步导入（存在行级错误时自动生成 <原文件名>-导入错误报告.xlsx 上传至对象存储供下载）
@PostMapping("/import")
public FileTaskResponse importCustomers(@RequestParam("file") MultipartFile file) throws IOException {
    FileTask task = excelFileTaskHelper.submitSingleSheetImport(
            "customer-import", file.getOriginalFilename(), file.getInputStream(),
            "客户", CustomerImportRow.class, 10_000, 200,
            customerImportService::validateRow,
            customerImportService::saveRow);
    return new FileTaskResponse(task.taskId());
}
```

### 方式二：直接使用底层 `FileTaskService`（自定义 CSV / PDF / 压缩包）

导出：

```java
@PostMapping("/export-csv")
public FileTaskResponse exportCsv(@RequestBody @Valid OrderExportQuery query) {
    FileTask task = fileTaskService.submitExport("order-csv-export", "订单.csv", context -> {
        List<OrderExportRow> rows = orderQueryService.listForExport(query);
        context.progress(50);
        csvWriter.write(rows, context.output());
        context.message("导出 " + rows.size() + " 行");
    });
    return new FileTaskResponse(task.taskId());
}
```

查询与下载：

```java
@GetMapping("/file-tasks/detail")
public FileTask detail(@RequestParam("taskId") String taskId) {
    return fileTaskService.find(taskId);
}

@GetMapping("/file-tasks/download-url")
public String downloadUrl(@RequestParam("taskId") String taskId) {
    return fileTaskService.downloadUrl(taskId, Duration.ofMinutes(10)).toString();
}
```

对象存储不对外开放时，用 `openResult(taskId)` 读取后由应用接口转发（配合 chaos-web 的 `AttachmentResponses` 设置下载文件名）。

## 规则与边界

- 只有提交人能查询和下载任务（同租户同用户）；其他人查询返回 `FILE_TASK_NOT_FOUND`，不区分“不存在”和“无权限”。没有提交人的任务（定时任务等无登录用户场景提交）不属于任何用户，`find` / `openResult` 一律查不到，由服务端代码用 `findInternal(taskId)` / `openResultInternal(taskId)` 读取（仍按当前租户隔离），不要把这两个方法直接暴露给终端用户接口。
- 任务抛出 `BizException` 时失败原因为其消息；其他异常记录 ERROR 日志，失败原因为通用提示，不把内部错误暴露给用户。
- 导入的上传文件在提交时复制到临时文件（multipart 临时文件在请求结束后会被删除），任务结束后删除。
- 在事务内提交时，任务记录随调用方事务写入，后台执行推迟到事务提交之后；事务回滚则任务不执行、暂存的上传文件被删除（指标 outcome `rolled_back`）。提交后线程池排队已满时无法再向调用方抛出 `FILE_TASK_RATE_LIMITED`，任务直接标记为失败（outcome `rejected`）。
- `submitImport(..., maxInputBytes)` 在复制上传文件时限制大小，超过上限立即停止复制并返回 `COMMON_BAD_REQUEST`；`ExcelFileTaskHelper` 使用 `max-import-bytes` 作为上限。
- 结果文件名只作为展示名保存，对象 key 为 `file-tasks/<日期>/<任务ID>/result.<扩展名>`；框架后台定时任务会按 `chaos.service.file-task.retention`（默认 `7d`）自动清理过期终态任务记录并联动删除对象存储中的结果文件（对象存储桶仍可配置生命周期规则作为兜底）。
- 任务在进程内执行：进程重启会中断正在执行的任务，后台巡检与启动巡检会将超过 `stale-after` 未刷新心跳的 `RUNNING` 任务和超过 `pending-stale-after` 未消费的僵尸 `PENDING` 任务标记为失败，用户需要重新提交。执行中的任务由框架后台心跳每分钟刷新一次最近更新时间，业务代码长时间不调用 `progress()` 也不会被误判为中断；`stale-after` 只需覆盖实例宕机后的发现时间。
- 执行期状态写入（进度、结束）要求库内仍是 `RUNNING`：任务已被超时扫描判为失败（例如实例长时间停顿导致心跳中断）时，下一次 `progress()` 会终止执行，已上传的结果文件被删除，任务保持失败（outcome `abandoned`），不会再被改回 `SUCCEEDED`，避免用户重新提交后同一批数据导入两次。
- **监控与运维**：框架自动上报 `chaos.file.tasks` 指标（标签 `type`、`outcome`：`succeeded`/`failed`/`error`/`rejected`/`rolled_back`/`abandoned`/`skipped`，`skipped` 表示排队期间任务已被判失败或删除、不再执行；告警规则见仓库 `deploy/observability/prometheus/chaos-alerts.yml`）；在内部管理端口（`management.server.port: 9090`）按需开启 `chaos.service.file-task.ops-endpoint.enabled=true` 后，可通过 `/actuator/chaosFileTasks` 查询跨租户任务积压并手动触发 `sweep`（清理僵尸任务）或 `purge`（归档过期任务）。
- 不适合需要跨实例调度、失败自动重试的任务，这类需求使用 MQ 或调度平台。
