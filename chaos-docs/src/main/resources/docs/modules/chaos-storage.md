# chaos-storage

## 职责

文件与对象存储能力模块。源码目录为 `chaos-storage`，对外 artifactId 为 `chaos-storage`；核心端口（`com.chaos.storage`）、本地存储（`com.chaos.storage.local`）及可选 OSS / MinIO 适配器（`com.chaos.storage.oss`、`com.chaos.storage.minio`）统一位于本模块（三方 SDK 均为 `<optional>true</optional>`）。

| 类型 | 说明 |
| --- | --- |
| `ObjectStorageClient` | 对象存储端口：put（可带用户元数据）/ get / delete / presignedGetUrl；4.4.0 起补齐 stat / exists / list / copy / presignedPutUrl / 分片上传 |
| `FileObject` | 写入结果，`size` 为实际写入的字节数（三个后端一致） |
| `ObjectStat` / `ObjectListing` / `UploadedPart` | 后端记录的对象元数据、一页列表、已上传分片 |
| `ObjectStorageException` | 统一运行期异常，按 `category()` 区分 `NOT_FOUND` / `ACCESS_DENIED` / `INVALID_ARGUMENT` / `UNAVAILABLE` / `UNKNOWN` |
| `ObjectStorageArguments` | bucket、objectKey、前缀、预签名 TTL、分片号、用户元数据统一校验 |
| `StoragePolicy` | 上传策略：最大大小、contentType 白名单（支持 `image/*`）、魔数嗅探、是否允许预签名 PUT 直传 |
| `ContentTypeSniffer` | 按文件头识别 PNG / JPEG / GIF / WebP / PDF / GZIP / ZIP / HTML / SVG / XML / PE / ELF |
| `PolicyEnforcingObjectStorageClient` | 按策略校验 put、copy、分片上传、预签名 PUT 的装饰器 |

## 依赖方式

业务应用使用 `chaos-storage-starter`；application 层只需端口时依赖 `chaos-storage`。

## 配置

`chaos-storage-starter` 聚合 `chaos-autoconfigure`（storage）与 `chaos-storage`（含 OSS 与 MinIO 适配器）。
只需要端口抽象时依赖 `chaos-storage`；需要运行时自动装配时依赖 `chaos-storage-starter` 并引入对应云厂商 SDK（`aliyun-sdk-oss` 或 `minio`）且显式指定 `chaos.storage.provider`。

```yaml
chaos:
  storage:
    provider: minio        # 可选值：none（默认，不注册）| local（仅本地开发，生产阻断）| minio | oss
    minio:
      endpoint: http://localhost:9000
      access-key: ${MINIO_ACCESS_KEY}
      secret-key: ${MINIO_SECRET_KEY}
```

本地开发模式（`provider: local`，自动装配带 `@UnsafeForProduction` 标记的 `LocalObjectStorageClient`，生产模式下默认阻断启动）：

```yaml
chaos:
  storage:
    provider: local
    local-root-path: ./target/local-storage   # 为空时默认使用系统临时目录下的隔离目录
```

OSS：

```yaml
chaos:
  storage:
    provider: oss
    oss:
      endpoint: https://oss-cn-hangzhou.aliyuncs.com
      access-key-id: ${OSS_ACCESS_KEY_ID}
      access-key-secret: ${OSS_ACCESS_KEY_SECRET}
```

上传限制对 Local、OSS 与 MinIO 同时生效：

```yaml
chaos:
  storage:
    max-object-size: 20MB          # 为空不限制；大小未知的流式上传读取超限即中断
    allowed-content-types:         # contentType 白名单，支持通配；为空不限制普通类型（HTML/SVG 等仍拒绝）
      - image/*
      - application/pdf
```

内容类型不只看客户端声明值，默认还会读取文件头做魔数嗅探（`chaos.storage.sniff-content-type=true`）：

- 声明为 PNG、JPEG、GIF、WebP、PDF、GZIP、ZIP（含 docx / xlsx / pptx / odt 等基于 ZIP 的文档）而文件头不符：拒绝；
- 内容实际是 HTML、SVG、XML：按嗅探出的类型再走一遍白名单，这些类型只有显式列出才放行（把 HTML 声明成 `image/png` 或 `application/octet-stream` 不再能绕过）；
- 内容是 PE / ELF 可执行文件：只有白名单显式列出 `application/x-msdownload` / `application/x-elf` 才放行。

嗅探只识别上面这些特征明确的格式，识别不了的内容按声明值校验；它不能替代病毒扫描。确有以 `<?xml`、`<html` 开头的文本需要按 `text/plain` 等类型保存时，把对应的嗅探类型（`application/xml`、`text/html`）显式加入白名单，或关闭嗅探。

```yaml
chaos:
  storage:
    sniff-content-type: true       # 默认 true：按文件头核对内容类型
    presigned-put-enabled: false   # 默认 false：不签发预签名 PUT 直传地址
    local-cleanup:                 # 仅 provider=local：清理崩溃残留的暂存文件与未完成的分片上传
      enabled: true
      interval: 1h
      stale-after: 24h
```

> **可执行内容防存储型 XSS 保护**：即使 `allowed-content-types` 配置了 `image/*` 或 `text/*` 通配符，`StoragePolicy` 仍会**强制拦截** `image/svg+xml`、`text/html`、`application/xhtml+xml`、`text/javascript`、`application/javascript` 等可内嵌脚本的高危 MIME 类型（除非业务显式精确配置该完整 MIME 类型并自行隔离域名）。白名单为空时同样拒绝这些类型。MinIO / OSS 的预签名下载地址默认附带 `Content-Disposition: attachment`（`chaos.storage.presigned-attachment=true`），浏览器下载而不是在存储域名下渲染；需要内联预览时可关闭。

## 参数校验规则

所有适配器在调用 SDK 前执行，违反时抛出 `IllegalArgumentException`：

| 参数 | 规则 | 防止的问题 |
| --- | --- | --- |
| bucket | 非空 | — |
| objectKey | 非空；≤ 1024 字节；不以 `/` 开头；不含 `\` 和控制字符；不含 `.`、`..` 路径段 | 把用户文件名拼进 key 时通过 `../` 覆盖其他用户或租户的对象 |
| 预签名 TTL | 1 秒 ≤ ttl ≤ 7 天 | `null` 导致 NPE；超过 S3/MinIO 上限在运行期才报错 |

## 示例

```java
// 推荐：由服务端生成 key，不直接使用用户文件名
String key = tenantId + "/avatar/" + UUID.randomUUID() + extension;
objectStorageClient.put("user-files", key, inputStream, size, contentType);

URL url = objectStorageClient.presignedGetUrl("user-files", key, Duration.ofMinutes(10));
```

大小未知时 `size` 传 `-1`，适配器会使用分块/chunked 上传；配置了 `max-object-size` 时读取超限立即中断
（抛出 `IllegalArgumentException`）。返回的 `FileObject.size()` 始终是实际写入的字节数。

元数据、列表、复制：

```java
objectStorageClient.put("user-files", key, inputStream, -1, "image/png", Map.of("uploader", userId));

ObjectStat stat = objectStorageClient.stat("user-files", key);      // size / contentType / lastModified / etag / userMetadata
boolean present = objectStorageClient.exists("user-files", key);    // 不存在返回 false，不抛异常

String cursor = null;
do {
    ObjectListing page = objectStorageClient.list("user-files", tenantId + "/avatar/", cursor, 200);
    page.objects().forEach(object -> handle(object.objectKey(), object.size()));
    cursor = page.nextCursor();                                      // 没有下一页时为 null
} while (cursor != null);

objectStorageClient.copy("user-files", key, "archive", "2026/" + key); // 服务端复制，类型和用户元数据一起复制
```

`list` 递归列出前缀下的对象，按 key 升序。MinIO / OSS 的列表接口不返回内容类型和用户元数据（`ObjectStat.contentType()` 为 `null`），需要时对单个对象调用 `stat`。

分片上传（大文件）：

```java
String uploadId = objectStorageClient.initiateMultipartUpload("videos", key, "video/mp4");
List<UploadedPart> parts = new ArrayList<>();
try {
    int partNumber = 1;
    for (InputStream chunk : chunks) {                               // 除最后一片外每片不小于 5 MiB
        parts.add(objectStorageClient.uploadPart("videos", key, uploadId, partNumber++, chunk, chunkSize));
    }
    objectStorageClient.completeMultipartUpload("videos", key, uploadId, parts);
} catch (RuntimeException ex) {
    objectStorageClient.abortMultipartUpload("videos", key, uploadId); // 释放已上传的分片，幂等
    throw ex;
}
```

预签名 PUT 直传（需要 `chaos.storage.presigned-put-enabled=true`）：

```java
URL uploadUrl = objectStorageClient.presignedPutUrl("user-files", key, Duration.ofMinutes(10), "image/png");
// 客户端：PUT uploadUrl，Content-Type 必须与上面一致
// 上传完成回调里复核后再登记对象
ObjectStat uploaded = objectStorageClient.stat("user-files", key);
if (uploaded.size() > limit || !"image/png".equals(uploaded.contentType())) {
    objectStorageClient.delete("user-files", key);
}
```

直传不经过应用服务，`max-object-size` 和魔数嗅探在上传时都不生效，所以默认关闭；开启后必须像上面这样在服务端复核。

## 错误处理

| 情况 | 异常 |
| --- | --- |
| bucket / objectKey / TTL / 分片号非法，上传策略不允许（类型、大小、嗅探不符、直传未开启） | `IllegalArgumentException` |
| 后端运行期错误 | `ObjectStorageException`，`category()` 给出类别，`getCause()` 是厂商 SDK 的原始异常 |
| 后端不支持的可选操作（本地卷的预签名 GET / PUT，自定义实现未覆盖的新方法） | `UnsupportedOperationException` |

```java
try (InputStream in = objectStorageClient.get(bucket, key)) {
    // ...
} catch (ObjectStorageException ex) {
    if (ex.isNotFound()) {
        throw new BizException(FileErrorCode.FILE_NOT_FOUND);
    }
    throw ex;   // UNAVAILABLE 可以重试，ACCESS_DENIED 是配置问题
}
```

4.4.0 之前三个后端的异常各不相同（MinIO `IllegalStateException`、OSS 原样的 `OSSException`、Local `UncheckedIOException`），
按这些类型捕获的代码需要改为捕获 `ObjectStorageException`。

## 注意事项

- `put` 的输入流和 `get` 返回的输入流都由调用方关闭。
- 校验只保证 key 不会越出前缀，业务仍需自行保证租户前缀来自认证上下文。
- 自动注册的 `ObjectStorageClient` 是 `PolicyEnforcingObjectStorageClient` 包装后的实例；
  自定义 Bean 若需要上传限制，需自行包装。
- 同一应用需要多存储路由时，由业务注册自己的组合 `ObjectStorageClient` 实现。
- 新增存储产品时放到 `com.chaos.storage.<adapter>` 包下（三方 SDK 设为 `optional`），并补充对应的自动装配条件。

### OSS 与 MinIO 适配器行为

- **OSS（`OssObjectStorageClient`）**：`size < 0` 时不设置 `Content-Length`，使用 chunked 上传；预签名 URL 有效期 1 秒 ~ 7 天；建议生产使用 RAM 子账号或 STS 临时凭证。
- **OSS**：分片上传使用 OSS 原生接口；`uploadPart` 的 `size` 传 `-1` 时会先把整片读进内存。预签名 PUT 会把 `Content-Type` 带进签名，客户端必须原样发送。
- **MinIO（`MinioObjectStorageClient`）**：`size < 0`（大小未知）时使用 10 MiB 分块上传；预签名 URL 有效期上限 7 天。分片上传只用 `MinioClient` 的公开接口实现：分片先存为保留前缀 `.chaos-multipart/<uploadId>/` 下的临时对象，完成时由服务端 `composeObject` 合并后删除。该前缀不能作为业务 objectKey，也不会出现在 `list` 结果里；没有调用 `abortMultipartUpload` 的废弃上传会留在这个前缀下，建议给它配置生命周期过期规则。预签名 PUT 的查询串签名不包含 `Content-Type`，对象类型以客户端实际发送的为准。

## 本地卷与可选文档检查

`com.chaos.storage.local.LocalObjectStorage` 提供有约束的相对键、原子写入、流式大小和 SHA-256；调用方拥有输入流并负责授权。根目录内部拒绝符号链接，宿主必须禁止非可信进程并发修改卷。

`LocalObjectStorageClient` 实现 `ObjectStorageClient` 的全部操作（预签名除外），bucket 为独立子目录，大小返回实际写入值；设置 `chaos.storage.provider=local` 时由自动装配注册默认开发 Bean（带 `@UnsafeForProduction`，生产 profile 下阻断启动）。`presignedGetUrl` / `presignedPutUrl` 抛出 `UnsupportedOperationException`，本地模式由应用接口提供鉴权流式上传下载。

本地卷的目录布局：

| 路径 | 内容 |
| --- | --- |
| `<root>/<bucket>/<objectKey>` | 对象内容 |
| `<root>/.chaos-meta/<bucket>/..` | 对象元数据（内容类型、SHA-256、用户元数据），`stat` 的 `etag` 即内容 SHA-256 |
| `<root>/.chaos-multipart/<uploadId>/` | 未完成的分片上传 |
| `<root>/.chaos-tmp/` | 写入中的暂存文件 |

写入先落到 `.chaos-tmp`，完整写入后才原子移动到目标位置，所以进程崩溃不会在对象目录里留下半截文件。
以 `.chaos-` 开头的顶层目录和形如 `.upload-*.tmp` 的文件名不能作为对象键读写，也不会被 `list` 返回
（旧版本把暂存文件放在对象目录里，崩溃残留可以被当作对象读到）。自动装配注册的 `local-storage-cleanup` 周期任务
按 `chaos.storage.local-cleanup.*` 删除超过 `stale-after` 没有变动的暂存文件和分片上传。
`list` 每页都会遍历 bucket 目录，只适合开发环境的数据量。

文档格式校验工具 `FileSignatures` 与 `OfficeDocuments` 现归入 `chaos-excel`（`com.chaos.excel.document`）。前者仅识别 PDF/图片/OLE/OOXML 签名，不代表安全或完全可解析；后者严格检查 Office 主内容类型、宏和加密，抛出携带技术 Reason 的 `Rejected`，由业务映射错误。该能力依赖 POI，不包含在默认 `chaos-storage-starter` 中。

两个 Office 路径均由调用方传入 `ZipArchives.Limits`；JDK ZIP 检查使用中心目录，支持 ZIP64，内存输入会临时落盘并清理。业务允许的格式、上传大小、租户路径、文件确认及删除时机由调用方持有。
