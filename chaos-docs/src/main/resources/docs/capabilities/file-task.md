# 异步导入导出任务

大批量导出、导入不在请求线程里同步执行（容易超时、占满连接池）：提交后立即返回任务 ID，后台执行，结果文件存入对象存储，
前端轮询任务状态后下载。

## 组成（chaos-service，包 `com.chaos.service.task`）

| 类型 | 说明 |
| --- | --- |
| `FileTaskService` | 提交导出 / 导入任务、查询任务、下载结果；有界线程池，提交时的租户、用户、trace 在后台线程中恢复 |
| `FileTaskJob` / `FileTaskContext` | 业务逻辑：读上传文件 `input()`、写结果文件 `output()`、上报进度 `progress()`、结果说明 `message()` |
| `FileTaskRepository` | 任务存储：`InMemoryFileTaskRepository`（仅开发）、`JdbcFileTaskRepository`（`chaos_file_task` 表） |

依赖 `chaos-storage-starter` 提供的 `ObjectStorageClient`（MinIO / OSS / 本地）。

## 配置

```yaml
chaos:
  service:
    file-task:
      bucket: file-tasks         # 配置后启用
      store: jdbc                # memory（仅开发）| jdbc
      concurrency: 2             # 同时执行的任务数
      queue-capacity: 100        # 排队上限，满了拒绝提交（FILE_TASK_RATE_LIMITED，429）
      stale-after: 30m           # 启动时把超过该时间未更新的 PENDING / RUNNING 任务标记为失败
```

`store: jdbc` 前按方言执行 chaos-service 中的 `db/chaos-file-task-schema-{mysql,postgresql,h2}.sql`。

## 使用

导出（`chaos-excel` 写 xlsx）：

```java
@PostMapping("/export")
public FileTaskResponse export(@RequestBody @Valid OrderExportQuery query) {
    FileTask task = fileTaskService.submitExport("order-export", "订单.xlsx", context -> {
        List<OrderExportRow> rows = orderQueryService.listForExport(query);   // 后台线程中租户隔离照常生效
        context.progress(50);
        excelExporter.write(rows, OrderExportRow.class, context.output());
        context.message("导出 " + rows.size() + " 行");
    });
    return new FileTaskResponse(task.taskId());
}
```

导入（错误行写入结果文件作为错误报告）：

```java
@PostMapping("/import")
public FileTaskResponse importCustomers(@RequestParam("file") MultipartFile file) throws IOException {
    FileTask task = fileTaskService.submitImport("customer-import", file.getInputStream(), "导入错误报告.xlsx", context -> {
        ImportResult result = customerImportService.importFrom(context.input(), context::progress);
        if (result.hasErrors()) {
            result.writeErrorReport(context.output());
        }
        context.message("成功 " + result.successCount() + " 行，失败 " + result.errorCount() + " 行");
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

- 只有提交人能查询和下载任务（同租户同用户）；其他人查询返回 `FILE_TASK_NOT_FOUND`，不区分“不存在”和“无权限”。
- 任务抛出 `BizException` 时失败原因为其消息；其他异常记录 ERROR 日志，失败原因为通用提示，不把内部错误暴露给用户。
- 导入的上传文件在提交时复制到临时文件（multipart 临时文件在请求结束后会被删除），任务结束后删除。
- 结果文件名只作为展示名保存，对象 key 为 `file-tasks/<日期>/<任务ID>/result.<扩展名>`；结果文件的清理由对象存储的生命周期规则负责。
- 任务在进程内执行：进程重启会中断正在执行的任务，启动时这些任务被标记为失败，用户需要重新提交。长任务应定期调用 `progress()`，
  它同时刷新任务的最近更新时间（至少每分钟一次），避免被其他实例重启时误判为中断。
- 不适合需要跨实例调度、失败自动重试的任务，这类需求使用 MQ 或调度平台。
