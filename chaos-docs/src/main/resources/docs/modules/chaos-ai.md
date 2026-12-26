# chaos-ai

## 职责

对话模型能力模块：业务代码只依赖与厂商无关的端口（`com.chaos.ai`），通过配置接入公有云模型、国产模型与私有化部署，换模型只改配置。

| 类型 | 说明 |
| --- | --- |
| `ChatModel` | 对话模型端口：`chat`（同步）、`stream`（流式）、`info`（厂商、模型 ID、能力声明） |
| `ChatModels` | 按逻辑名称取模型（`get("assistant")`、`getDefault()`），业务代码注入它而不是具体实现 |
| `ChatRequest` / `ChatMessage` / `ContentPart` | 请求与消息：系统提示词、对话历史、多模态内容片段（文本与图片）、工具、最大输出 token、厂商专有参数 |
| `ChatResponse` / `TokenUsage` / `FinishReason` | 结果：文本、推理过程、工具调用、用量（含缓存命中）、停止原因 |
| `ToolSpec` / `ToolCall` | 工具定义（JSON Schema）与模型发起的调用 |
| `ChatStreamListener` / `ChatStreamHandle` | 流式回调与控制（取消、完成信号） |
| `ModelCapabilities` | 能力声明：工具调用、流式、图片、上下文窗口；发送前检查 |
| `AiException` / `AiErrorCode` | 统一错误：限流、超时、不可用、内容审核未通过、能力不支持、其它；`retryable()` 指示是否值得重试或切换模型 |
| `ProviderPayload` | 厂商原始的助手消息内容（例如 Claude 的推理块与签名），下一轮原样回放 |
| `openai.OpenAiCompatibleChatModel` | OpenAI 兼容接口（`/chat/completions`）的实现 |
| `anthropic.AnthropicChatModel` | Claude 的实现，基于官方 `anthropic-java` SDK |
| `support.FallbackChatModel` | 按顺序回退的组合模型 |
| `support.QuotaChatModel` / `TokenQuota` / `TokenUsageStore` | 按租户、用户的每日 token 配额；`redis.RedisTokenUsageStore` 为多实例计数 |
| `support.MaskingChatModel` / `RegexTextMasker` | 发送前脱敏 |
| `support.ObservedChatModel` / `AiCallListener` | 调用结束通知；`micrometer.MicrometerAiCallListener` 记录指标，`audit.AuditAiCallListener` 写审计 |
| `assistant.ChatAssistant` / `ChatAssistants` | 对话助手：会话历史、工具调用循环、敏感操作确认、流式输出 |
| `tool.AiTool` / `AiToolParam` / `ToolCallback` / `ToolRegistry` | 把 Bean 方法暴露为工具，参数 JSON Schema 由方法签名生成 |
| `memory.ChatMemory` | 会话历史存储；`InMemoryChatMemory`（开发）与 `redis.RedisChatMemory`（多实例） |
| `structured.StructuredChat` | 让模型按 Java 类型返回结果，本地校验并自动重试（4.4.0+） |
| `prompt.Prompts` / `PromptRepository` | 提示词版本与灰度发布（4.4.0+） |
| `support.ModelPrice` / `evaluation.Evaluation` | 调用费用统计；提示词与模型的离线评测（4.4.0+） |
| `embedding.EmbeddingModels` / `rag.KnowledgeBases` | 向量模型与带租户、权限过滤的知识库（4.4.0+） |
| `mcp.McpToolServer` / `McpRemoteTools` | 向外部 AI 客户端开放工具，或引入外部 MCP 服务的工具（4.4.0+） |

## 支持的厂商

`type: openai-compatible`（默认值）覆盖：

| 类别 | 厂商 / 部署方式 | `base-url` 示例 |
| --- | --- | --- |
| 国产模型 | 通义千问（DashScope 兼容模式） | `https://dashscope.aliyuncs.com/compatible-mode/v1` |
| | DeepSeek | `https://api.deepseek.com/v1` |
| | 智谱 GLM | `https://open.bigmodel.cn/api/paas/v4` |
| | Kimi（Moonshot） | `https://api.moonshot.cn/v1` |
| | 豆包（火山方舟） | `https://ark.cn-beijing.volces.com/api/v3` |
| 私有化部署 | vLLM / SGLang / Xinference | `http://<host>:<port>/v1` |
| | Ollama | `http://<host>:11434/v1` |

各家地址以厂商文档为准。

`type: anthropic` 接入 Claude，需要在业务应用中额外引入官方 SDK（版本由 `chaos-dependencies` 管理）：

```xml
<dependency>
    <groupId>com.anthropic</groupId>
    <artifactId>anthropic-java</artifactId>
</dependency>
```

SDK 会带入 Jackson 2、Kotlin 标准库与 OkHttp，因此没有放进 `chaos-ai-starter`。`base-url` 留空表示官方地址；
经企业网关转发时填网关地址（不含 `/v1`）。

适配器处理的差异：推理内容字段 `reasoning_content` / `reasoning`、缓存命中字段 `prompt_tokens_details.cached_tokens` / `prompt_cache_hit_tokens`、
智谱的 `sensitive` 停止原因、出错时仍返回 200 的 JSON 错误体，以及内容审核错误码（默认识别 DashScope `data_inspection_failed`、
OpenAI `content_filter`、智谱 `1301`，可通过 `content-filter-codes` 补充）。

## 依赖方式

业务应用使用 `chaos-ai-starter`；只需要端口类型（例如在 application 层定义接口）时依赖 `chaos-ai`。

## 配置

```yaml
chaos:
  ai:
    default-model: assistant
    providers:
      qwen:
        base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
        api-key: ${DASHSCOPE_API_KEY}
      local:
        base-url: http://vllm.ai.svc.cluster.local:8000/v1
        read-timeout: 300s          # 私有化部署的推理模型生成较慢
    models:
      assistant:                    # 业务代码使用的名称
        provider: qwen
        model: qwen-max
        max-tokens: 4096
      sensitive:                    # 数据不出域的场景走私有化模型
        provider: local
        model: qwen3-32b
        tools: false                # 该模型未开启工具调用
        context-window: 32768
```

完整属性见[配置参考](../configuration-reference.md)中的 `chaos.ai.*`。

接入 Claude 并在出错时回退到国产模型：

```yaml
chaos:
  ai:
    providers:
      claude:
        type: anthropic
        api-key: ${ANTHROPIC_API_KEY}
        read-timeout: 300s          # 同步调用等待完整结果；推理模型思考时间较长
        stream-idle-timeout: 120s
      qwen:
        base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
        api-key: ${DASHSCOPE_API_KEY}
    models:
      assistant:
        provider: claude
        model: claude-opus-5-5
        max-tokens: 16000           # Claude 必须提供，推理也计入
        mask-input: true            # 发往境外公有云前脱敏
        fallbacks: [backup]
      backup:
        provider: qwen
        model: qwen-max
```

- API Key 通过环境变量或密钥管理注入。生产模式下，带 API Key 的连接如果用明文 `http://` 指向公网地址会拒绝启动；
  回环、内网 IP、单段主机名（Kubernetes Service）与 `.local`、`.internal`、`.svc` 域名不受限制。
- 配置错误（模型引用了不存在的连接、缺少 `base-url` 或 `model`、`default-model` 不存在）在启动时报错并给出修复建议。
- 厂商专有参数（如 `temperature`、通义千问的 `enable_thinking`）通过 `ChatRequest.Builder#providerOption` 按请求传入；
  框架管理的字段（`model`、`messages`、`tools`、`stream`、`stream_options`）不能覆盖。

## 使用

```java
@Service
public class AssistantService {

    private final ChatModels chatModels;

    public AssistantService(ChatModels chatModels) {
        this.chatModels = chatModels;
    }

    public String answer(String question) {
        ChatResponse response = chatModels.get("assistant").chat(ChatRequest.builder()
                .system("你是客服助手，只回答与本公司产品相关的问题。")
                .user(question)
                .build());
        return response.text();
    }
}
```

流式输出（例如通过 SSE 推给前端）：

```java
ChatStreamHandle handle = chatModels.get("assistant").stream(request, new ChatStreamListener() {
    @Override public void onText(String delta) { emitter.send(delta); }
    @Override public void onComplete(ChatResponse response) { emitter.complete(); }
    @Override public void onError(AiException error) { emitter.completeWithError(error); }
});
emitter.onCompletion(handle::cancel);   // 用户断开后停止生成，避免继续消耗 token
```

回调在 I/O 线程上按顺序执行，不要在回调里做阻塞操作。`onComplete` 与 `onError` 恰好调用一个；调用方 `cancel()` 后都不再调用。

工具调用由调用方执行并回传结果：

```java
ChatRequest request = ChatRequest.builder().user("查一下订单 1001 的状态").tool(orderStatusTool).build();
ChatResponse response = model.chat(request);
while (response.hasToolCalls()) {
    ChatRequest.Builder next = request.toBuilder().message(response.toMessage());
    for (ToolCall call : response.toolCalls()) {
        next.message(ChatMessage.toolResult(call.id(), execute(call)));   // 参数由模型生成，执行前必须校验
    }
    request = next.build();
    response = model.chat(request);
}
```

Claude 的推理（thinking）块在工具调用循环中必须原样带回。`ChatResponse.toMessage()` 会把完整的原始内容放进
`ChatMessage.providerPayload()`，下一轮由 Claude 适配器原样回放；持久化对话历史时请一并保存该字段。其它厂商的适配器会忽略它，
所以回退到其它厂商后对话仍能继续，只是带不过去首选模型的推理内容。

推理过程默认不返回文本；需要展示推理摘要时按请求传入 `providerOption("thinking", Map.of("type", "adaptive", "display", "summarized"))`，
通过 `onReasoning` 回调和 `ChatResponse.reasoning()` 获取。用 `providerOption("output_config", Map.of("effort", "low"))`
控制推理强度（影响延迟与成本）。

### 多模态输入（图片）

用户消息可通过 `ContentPart` 携带内联 Base64 图片（`image/png`、`image/jpeg`、`image/webp`、`image/gif`，单张不超过 10 MiB）
或 `https://` 图片地址；纯文本消息仍按字符串发送以保持兼容：

```java
ChatRequest request = ChatRequest.builder()
        .user("识别这张委托单里的样品名称", List.of(
                ContentPart.imageData("image/png", imageBytes),
                ContentPart.imageUrl("https://cdn.example.com/sample.jpg", "high")))
        .build();
```

- 发送前按 `chaos.ai.models.<name>.vision`（默认 `false`）校验，未开启时抛出 `AI_CAPABILITY_UNSUPPORTED`；
  `FallbackChatModel` 会自动跳过不支持视觉的候选模型。
- OpenAI 兼容适配器编码为 `content` 数组（`image_url` + `data:` URI 或 HTTPS 地址，可选 `detail`）；
  Anthropic 适配器编码为 `image` 内容块（`base64` / `url` source，忽略 `detail`）。
- 开启 `mask-input` 时仅脱敏 `TextPart`，不改动图片 Base64 数据与图片地址。
- `ChatAssistant` 提供接收 `List<ContentPart>` 的 `chat` / `stream` 重载；同一轮工具调用循环内保留图片，
  写入 `ChatMemory` 历史时自动替换为 `[图片]` 占位文本，避免 Redis 存储膨胀或复用过期签名链接。
  SSE 场景可直接调用 `AssistantSse.stream(assistant, id, parts)` / `AssistantFlux.stream(assistant, id, parts)`，或通过 `AssistantSse.emit` / `AssistantFlux.events` 自定义桥接。

## 回退

`chaos.ai.models.<name>.fallbacks` 列出备用模型（`models` 下的其它 key）。首选模型抛出可重试错误
（`AI_RATE_LIMITED`、`AI_TIMEOUT`、`AI_UNAVAILABLE`）时依次尝试备用模型；鉴权失败、内容审核未通过等不可重试错误直接抛出。

- 不支持请求所需能力（工具调用、流式）的备用模型会被跳过。
- 流式调用只在还没有输出任何内容时回退，不会把两个模型的回复拼在一起。
- 备用模型只用自身的连接和能力声明，不会继续套用它自己的 `fallbacks`。

## 配额

```yaml
chaos:
  ai:
    quota:
      enabled: true
      tenant-daily-tokens: 2000000
      user-daily-tokens: 200000
      zone: Asia/Shanghai          # 按该时区划分自然日，默认系统时区
```

- 调用前检查当天已用量（输入加输出 token），达到上限抛出 `AI_QUOTA_RATE_LIMITED`（HTTP 429，不可重试）；调用成功后按实际用量累加，
  因此最后一次调用可能略超上限。流式调用被取消、输出一部分后失败、等待时线程被中断，或厂商没有返回用量时，
  按请求与已收到的内容用 `TokenEstimator` 估算后计入；需要自行计费时也可以直接使用它。
- 租户、用户取自发起调用时的请求上下文；后台任务等没有上下文的调用不受对应维度限制。
- 各租户上限不同、或由管理员在页面上维护时，注册一个 `TokenQuotaLimits`，配置里的两个上限不再使用（`enabled`、`zone` 仍然有效）。
  每次调用都会读取，实现要用本地缓存；抛出异常时按没有上限处理并记录告警。
- `TokenQuota.usage(tenantId, userId)` 返回当天的用量、上限与重新计数的时间，用于向用户展示。没有上限的维度不计数。
- 存在 `RedissonClient`（`chaos-redis-starter`）时使用 Redis 计数，多实例共享；否则为进程内计数，生产模式下拒绝启动
  （放行名称 `in-memory-token-usage-store`）。计数存储故障时放行并记录告警。

## 脱敏

`mask-input: true` 的模型在发送前对用户消息和工具结果做脱敏，内置手机号、身份证号、银行卡号、邮箱规则（保留首尾），可追加自定义规则：

```yaml
chaos:
  ai:
    masking:
      rules:
        - name: plate
          pattern: "[京沪粤][A-Z][0-9A-Z]{5}"
          replacement: "***"
```

脱敏按具体模型生效：同一逻辑模型回退到私有化部署时可以不脱敏。正则只能覆盖格式固定的数据，姓名、地址等无法识别；
数据不能出域的场景应使用私有化部署。脱敏后模型看不到原始值，需要模型回填这些值的工具调用会拿到脱敏后的值。

## 指标与审计

每次实际发往厂商的调用（回退时每次尝试各算一次）都会通知 `AiCallListener`：

- 存在 `MeterRegistry` 时记录 `chaos.ai.calls`（标签 `model`、`provider`、`outcome`、`error`）、`chaos.ai.call.duration`、
  `chaos.ai.tokens`（标签 `type`：input / output / cache_read），配置单价后还有 `chaos.ai.cost`。`deploy/observability` 中的 `ChaosAiCallsFailing` 告警基于前者。
- `chaos.ai.audit.enabled=true` 且引入了 chaos-audit 时写入审计，动作为 `ai.chat`，记录用户、租户、模型、用量、耗时与结果，不记录提示词与回复。
- 自定义计费、日志等：注册 `AiCallListener` Bean 即可，回调同步执行，不要阻塞。

## 对话助手

`ChatModel` 只负责一次调用；`ChatAssistant` 在它之上管理一整段对话：加载历史、调用模型、执行工具、再调用模型，
直到模型给出最终回复，并把本轮消息写回历史。

```yaml
chaos:
  ai:
    default-model: assistant
    assistants:
      support:
        system-prompt: 你是商城客服，只回答订单、物流与售后问题。
        tools: [orderStatus, cancelOrder]   # @AiTool 名称，* 表示全部；默认不提供工具
        max-tool-rounds: 8
        max-history-messages: 40
    memory:
      max-messages: 200
      ttl: 7d
```

工具是普通 Bean 上的方法，调用经代理执行，`@Transactional`、`@Permission` 等照常生效：

```java
@Component
public class OrderTools {

    @AiTool(description = "按订单号查询当前用户的订单状态与物流信息")
    public OrderStatus orderStatus(@AiToolParam(description = "订单号") String orderNo) {
        return orderQueryService.statusOfCurrentUser(orderNo);
    }

    @AiTool(description = "取消当前用户的未发货订单", confirm = true)
    public void cancelOrder(String orderNo, @AiToolParam(required = false) String reason) {
        orderCommandService.cancel(orderNo, reason);
    }
}
```

- 参数 JSON Schema 由方法签名生成（基本类型、字符串、枚举、日期时间、集合、Map、record 与普通类）；参数名需要
  `-parameters` 编译（`chaos-boot-parent` 已开启）或 `@AiToolParam(name = ...)`。
- 返回 `String` 原样交给模型，返回 `void` 时为 `{"result":"ok"}`，其它类型序列化为 JSON；超过
  `max-tool-result-chars` 截断。
- 参数缺失或类型不对、`BizException` 的消息会返回给模型让它修正或解释；其它异常只告诉模型“执行失败”，详情记日志。
- **模型生成的参数不可信**：工具内部按当前用户校验数据归属，不要因为“是模型调的”就放宽。

### 会话与确认

```java
AssistantReply reply = assistants.get("support").chat(conversationId, "帮我取消订单 1001");
if (reply.awaitingConfirmation()) {
    // 展示 reply.pendingToolCalls()（工具说明 + 参数），用户点确认后：
    reply = assistants.get("support").confirm(conversationId, Set.of(pendingId));
}
```

- 会话按“租户 + 用户 + 助手 + 会话 ID”隔离，用户只能读写自己的会话；会话 ID 只允许字母、数字、`_`、`-`，最长 64。
- `confirm = true` 的工具不会自动执行，本轮暂停并返回 `pendingToolCalls`；`confirm` 中未列出的调用视为用户拒绝。
  用户没有确认而是直接发新消息时，待确认的调用视为取消，模型会收到“未执行”的结果。
- 一轮内工具调用超过 `max-tool-rounds` 时停止并回复提示，防止模型陷入循环。
- 模型调用失败时：本轮还没执行过工具则不写历史（用户可直接重试）；已执行过工具则把已发生的部分写入历史，避免重试时重复执行。
- 等待确认的工具执行前会原子认领，并发确认只执行一次，其余请求抛出 `IllegalStateException`。工具已执行但结果没能写入历史时
  认领保留到会话过期，不能再次确认；用户直接追问时模型会收到“结果未知”。自定义 `ChatMemory` 需覆盖 `claimToolCall` /
  `releaseToolCall` 才有这层保护。
- 除上述认领外，同一会话的并发请求不加锁，界面上应在一轮结束前禁止再次发送。

会话历史默认存储在进程内（单实例开发用）；存在 `RedissonClient` 时自动改用 Redis。生产模式下配置了助手却仍是进程内存储会拒绝启动
（豁免名 `in-memory-chat-memory`）。

### 流式输出（SSE）

Servlet 应用用 `chaos-web` 的 `AssistantSse`，WebFlux 应用用 `chaos-web-reactive` 的 `AssistantFlux`，事件格式相同：

```java
@PostMapping(path = "/api/assistant/{id}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public SseEmitter chat(@PathVariable String id, @RequestBody MessageRequest request) {
    return AssistantSse.stream(assistants.get("support"), id, request.message());
}

@PostMapping(path = "/api/assistant/{id}/confirmations", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public SseEmitter confirm(@PathVariable String id, @RequestBody ConfirmRequest request) {
    return AssistantSse.confirm(assistants.get("support"), id, request.approvedToolCallIds());
}
```

| 事件 | data |
| --- | --- |
| `text` | 一段回复文本（纯文本） |
| `reasoning` | 一段推理过程增量文本（纯文本，仅推理模型触发） |
| `tool` | `{"name": "orderStatus"}`，即将执行的工具，可提示“正在查询…” |
| `done` | `{"text", "finishReason", "usage", "pendingToolCalls"}`，`pendingToolCalls` 非空时等待确认 |
| `error` | `{"code", "message"}`，`message` 可直接展示 |

客户端断开时取消模型调用。助手在独立的虚拟线程上运行，发起请求时的租户、用户、链路与 Spring Security 上下文会带过去，
工具方法上的权限注解按当前用户判断。

### 示例与集成测试

- 完整示例：`example-crm` 的坐席助手（`assistant` 包），见 [chaos-examples](chaos-examples.md#crm-坐席助手chaos-ai)。
- `RedisAiStoresIT`：真实 Redis 上的会话历史与配额计数，`-Pchaos-integration-test verify` 时运行。
- `OllamaChatModelIT`：对接真实 Ollama 的同步、流式与助手工具循环冒烟测试，需要下载模型，默认跳过；
  `CHAOS_IT_OLLAMA=true` 启用，`CHAOS_IT_OLLAMA_MODEL` / `CHAOS_IT_OLLAMA_IMAGE` 覆盖模型与镜像。

## 结构化输出（4.4.0+）

```java
record Ticket(@AiField(description = "问题分类") Category category, @AiField(description = "一句话摘要") String summary) { }

Ticket ticket = StructuredChat.of(chatModels.getDefault())
        .call(ChatRequest.of("提取工单信息：" + userText), Ticket.class).value();
```

- 结果先按 JSON Schema 约束，再在本地反序列化并校验；不合格时把错误告诉模型重试，仍不合格抛出 `AI_OUTPUT_INVALID`。
- `chaos.ai.models.<名称>.structured-output` 声明模型的支持方式：`json-schema`、`json-object`（默认）或 `prompt`。
- 格式正确不代表内容正确：金额、单号等关键字段仍要用业务数据核对。

## 提示词版本与灰度（4.4.0+）

```yaml
chaos:
  ai:
    prompts:
      templates:
        service:
          active: v1
          candidate: v2
          candidate-percent: 10          # 同一会话始终使用同一版本
          versions:
            v1: { location: classpath:prompts/service-v1.md }
            v2: { location: classpath:prompts/service-v2.md }
    assistants:
      support:
        prompt: service                  # 与 system-prompt 二选一
        prompt-variables: { company: 某公司 }
```

- 版本号会写入调用审计，可以按版本比较费用与失败率。已经使用过的版本不要改内容，应新增版本。
- `store: jdbc` 时提示词保存在数据库，通过 `JdbcPromptRepository.add` 与 `publish` 在线发布，表结构见
  `db/chaos-ai-prompt-schema-*.sql`；新版本最迟在 `release-cache-ttl`（默认 30 秒）后生效。
- 不要把终端用户的输入作为变量填进系统提示词，否则用户可以改写系统指令。

## 费用与评测（4.4.0+）

配置单价后，每次调用的费用写入指标 `chaos.ai.cost`（标签 `model`、`provider`、`currency`）与审计：

```yaml
chaos:
  ai:
    models:
      assistant:
        price: { currency: CNY, input-per-million: 2.4, output-per-million: 9.6, cached-input-per-million: 0.6 }
```

费用按配置单价估算，不等于厂商账单，不同币种不换算；向量模型的费用目前不统计。

`Evaluation` 用一组固定用例比较不同提示词或模型，建议放在单独的测试任务中运行，因为会真实调用模型并产生费用。

## 知识库（RAG，4.4.0+）

```yaml
chaos:
  ai:
    embeddings:
      default: { provider: qwen, model: text-embedding-v4, dimensions: 1024 }
    rag:
      enabled: true
      store: pgvector                    # 默认 memory 只用于开发，生产环境拒绝启动
      knowledge-bases:
        handbook:
          embedding: default
          description: 员工手册与报销制度   # 填写后注册为工具 search_handbook
    assistants:
      support:
        tools: [search_handbook]
```

```java
knowledgeBases.get("handbook").index(new KnowledgeDocument("doc-1", "差旅制度", text, url,
        Set.of(KnowledgeReaders.dept("9"), KnowledgeReaders.role("finance")), Map.of()));
```

- **权限在数据库里过滤**：先按租户隔离，再按文档的 `readers` 与当前用户的用户、部门、角色标识匹配。模型无法扩大范围。
  没有登录用户或没有租户时拒绝检索；单租户系统设置 `tenant-required: false`。
- 文档必须声明 `readers`，全员可见需要显式写 `KnowledgeReaders.EVERYONE`。原文档权限变化后要重新索引，框架不会自动同步。
- 部门标识取自 `SubjectAttributeResolver` 提供的 `deptId`、`deptIds`，下级部门不自动展开。需要其它规则时注册
  `KnowledgeAccessResolver` Bean。
- 建表脚本为 `db/chaos-ai-knowledge-schema-postgresql.sql`，需要 pgvector 0.8 及以上；`vector(1024)` 必须与
  `dimensions` 一致。更换向量模型后旧向量不再参与检索，需要重新索引全部文档。
- 只接收纯文本或 Markdown，PDF、Word 需要先提取文本。检索到的内容会发送给模型厂商，也可能包含诱导模型的文字，
  因此能修改数据的工具应设置 `confirm = true`。

## MCP（4.4.0+）

需要在业务应用中引入 `io.modelcontextprotocol.sdk:mcp`（版本由 `chaos-dependencies` 管理）。

### 向外部 AI 客户端开放工具

```yaml
chaos:
  ai:
    mcp:
      server:
        enabled: true
        tools: [orderStatus, cancelOrder]   # 必须逐个列出，不支持 *
```

- 地址为 `POST /mcp`（Streamable HTTP，无状态）。请求必须携带本系统签发的访问令牌，工具以该用户的身份执行，
  `@Permission`、租户与数据权限照常生效；未登录返回 401。目前不提供 MCP 规范中的 OAuth 自动发现，令牌需要在客户端手工配置。
- 带 `Origin` 头的浏览器请求默认拒绝，用 `allowed-origins` 放行。
- `confirm = true` 的工具不会直接执行，而是返回确认编号。由业务在已登录的接口中调用 `ToolConfirmations.find` 展示参数，
  再调用 `approve` 或 `reject`；只有发起人本人可以确认，且只执行一次。**不要把确认做成工具**，否则模型可以批准自己。
- 登记确认之前先检查必填参数与类型，不合格时原因直接返回给模型。取值范围、额度等业务规则写成同一个类上参数相同的
  检查方法，用 `@AiTool(confirm = true, check = "方法名")` 指定；它不能修改数据，应标注与工具相同的 `@Permission`。
  等待确认期间数据可能变化，工具方法自身的校验不能省略。
- 生产环境必须填写 `allowed-clients`；确实要对任意客户端开放时，在 `chaos.production-safety.allowed-unsafe-defaults`
  中具名放行 `ai-mcp-any-client`。
- 开启 `chaos.ai.audit.enabled` 后，每次调用写入审计动作 `ai.tool`，不含参数与结果。

#### 供内部智能体平台使用

智能体平台用代表用户的令牌调用工具，写操作由用户在界面上确认：

```yaml
chaos:
  ai:
    mcp:
      server:
        enabled: true
        path: /internal/v1/mcp                     # 只走内网，网关不转发
        tools: [order_list_orders, order_close_order]
        allowed-clients: [agent-server]            # 只接受这些客户端的令牌；生产环境为空时拒绝启动
        confirmation-path: /api/order/admin/tool-confirmations
        delegated-clients: [agent-server]          # 代表用户持有令牌的客户端，不能调用确认接口；有 confirmation-path 时必填
```

- 确认接口为 `GET {confirmation-path}/{id}`、`POST …/{id}/approve`、`POST …/{id}/reject`，由浏览器用用户自己的令牌调用。
- 需要确认的调用返回 `structuredContent`：`{"status": "PENDING_CONFIRMATION", "confirmationId", "expiresAt"}`。
  用户处理后，调用方用工具 `chaos_confirmation_status`（参数 `id`）取回结果，状态见 `ToolConfirmationOutcome.Status`，至少保留一天。
  状态长时间停在 `RUNNING` 说明执行过程中服务中断，结果未知，不能当作没有执行而重试。
- 平台一侧用 `McpRemoteTools`：`availableSpecs()` 读取工具说明，`invoke(工具名, 参数)` 调用；请求头在每次调用时取得，可以按用户传递令牌。

### 使用外部 MCP 服务

```yaml
chaos:
  ai:
    mcp:
      clients:
        crm:
          url: https://mcp.example.com/mcp
          headers: { Authorization: "Bearer ${CRM_TOKEN}" }
          tools: [query_customer, create_lead]
          trusted-tools: [query_customer]     # 免确认，只应包含只读工具
    assistants:
      support:
        tools: [crm_query_customer]           # 名称为 <连接名>_<工具名>
```

- 只引入列出的工具；没有列入 `trusted-tools` 的每次执行都需要用户确认。当前用户的令牌不会转发给外部服务。
- 应用启动时连接并读取工具，连接失败或缺少工具会启动失败；外部服务长期不可用时先移除该连接。
- 调用失败不自动重试，因为请求可能已经在外部执行。

## 错误处理

| 错误码 | HTTP 状态 | 含义 | `retryable()` |
| --- | --- | --- | --- |
| `AI_RATE_LIMITED` | 429 | 厂商限流 | 是 |
| `AI_TIMEOUT` | 503 | 连接、响应或流空闲超时 | 是 |
| `AI_UNAVAILABLE` | 503 | 厂商 5xx、网络不可达、流被截断 | 是 |
| `AI_CONTENT_FORBIDDEN` | 403 | 内容未通过厂商审核 | 否 |
| `AI_CAPABILITY_UNSUPPORTED` | 500 | 模型未声明支持工具调用、流式或图片输入（发送前拒绝） | 否 |
| `AI_QUOTA_RATE_LIMITED` | 429 | 超出本系统设置的每日 token 配额 | 否 |
| `AI_PROVIDER_ERROR` | 500 | 鉴权失败、配额用尽、请求被拒、响应无法解析等，通常是配置问题 | 否 |

异常消息固定为错误码的默认文案，可以安全返回给终端用户；厂商返回的原始错误在 `providerDetail()` 中，只用于日志。
适配器本身不重试（Claude SDK 的内置重试也已关闭），切换备用模型用 `fallbacks`，其余由调用方按 `retryable()` 决定。
Claude 的拒答（`stop_reason=refusal`）以 `FinishReason.CONTENT_FILTER` 返回，不抛异常。

## 安全约束

- OpenAI 兼容适配器不跟随 HTTP 重定向，避免 API Key 被转发到其它主机；Claude 适配器的 HTTP 行为由官方 SDK 决定，
  `base-url` 只配置可信地址。
- 非流式响应体默认上限 8 MiB（`max-response-size`），错误响应最多读取 64 KiB。
- 非流式请求整体受 `read-timeout` 约束；流式请求两次数据间隔受 `stream-idle-timeout` 约束，卡住的连接会被主动断开。
- 模型生成的工具参数不可信，执行前必须解析并校验，执行时按当前用户做权限判断。
- 工具结果会进入对话历史并发送给模型厂商，不要在工具里返回与问题无关的敏感字段；需要时对模型启用 `mask-input`（工具结果同样会脱敏）。
