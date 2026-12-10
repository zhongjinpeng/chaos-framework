# chaos-ai

## 职责

对话模型能力模块：业务代码只依赖与厂商无关的端口（`com.chaos.ai`），通过配置接入公有云模型、国产模型与私有化部署，换模型只改配置。

| 类型 | 说明 |
| --- | --- |
| `ChatModel` | 对话模型端口：`chat`（同步）、`stream`（流式）、`info`（厂商、模型 ID、能力声明） |
| `ChatModels` | 按逻辑名称取模型（`get("assistant")`、`getDefault()`），业务代码注入它而不是具体实现 |
| `ChatRequest` / `ChatMessage` | 请求与消息：系统提示词、对话历史、工具、最大输出 token、厂商专有参数 |
| `ChatResponse` / `TokenUsage` / `FinishReason` | 结果：文本、推理过程、工具调用、用量（含缓存命中）、停止原因 |
| `ToolSpec` / `ToolCall` | 工具定义（JSON Schema）与模型发起的调用 |
| `ChatStreamListener` / `ChatStreamHandle` | 流式回调与控制（取消、完成信号） |
| `ModelCapabilities` | 能力声明：工具调用、流式、图片、上下文窗口；发送前检查 |
| `AiException` / `AiErrorCode` | 统一错误：限流、超时、不可用、内容审核未通过、能力不支持、其它；`retryable()` 指示是否值得重试或切换模型 |
| `openai.OpenAiCompatibleChatModel` | OpenAI 兼容接口（`/chat/completions`）的实现 |

## 支持的厂商

当前提供 OpenAI 兼容适配器（`type: openai-compatible`，默认值），覆盖：

| 类别 | 厂商 / 部署方式 | `base-url` 示例 |
| --- | --- | --- |
| 国产模型 | 通义千问（DashScope 兼容模式） | `https://dashscope.aliyuncs.com/compatible-mode/v1` |
| | DeepSeek | `https://api.deepseek.com/v1` |
| | 智谱 GLM | `https://open.bigmodel.cn/api/paas/v4` |
| | Kimi（Moonshot） | `https://api.moonshot.cn/v1` |
| | 豆包（火山方舟） | `https://ark.cn-beijing.volces.com/api/v3` |
| 私有化部署 | vLLM / SGLang / Xinference | `http://<host>:<port>/v1` |
| | Ollama | `http://<host>:11434/v1` |

各家地址以厂商文档为准。Claude 适配器（官方 SDK）在后续版本提供。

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

## 错误处理

| 错误码 | HTTP 状态 | 含义 | `retryable()` |
| --- | --- | --- | --- |
| `AI_RATE_LIMITED` | 429 | 厂商限流 | 是 |
| `AI_TIMEOUT` | 503 | 连接、响应或流空闲超时 | 是 |
| `AI_UNAVAILABLE` | 503 | 厂商 5xx、网络不可达、流被截断 | 是 |
| `AI_CONTENT_FORBIDDEN` | 403 | 内容未通过厂商审核 | 否 |
| `AI_CAPABILITY_UNSUPPORTED` | 500 | 模型未声明支持工具调用或流式（发送前拒绝） | 否 |
| `AI_PROVIDER_ERROR` | 500 | 鉴权失败、配额用尽、请求被拒、响应无法解析等，通常是配置问题 | 否 |

异常消息固定为错误码的默认文案，可以安全返回给终端用户；厂商返回的原始错误在 `providerDetail()` 中，只用于日志。
框架不自动重试，是否重试或切换备用模型由调用方按 `retryable()` 决定。

## 安全约束

- 不跟随 HTTP 重定向，避免 API Key 被转发到其它主机。
- 非流式响应体默认上限 8 MiB（`max-response-size`），错误响应最多读取 64 KiB。
- 非流式请求整体受 `read-timeout` 约束；流式请求两次数据间隔受 `stream-idle-timeout` 约束，卡住的连接会被主动断开。
- 模型生成的工具参数不可信，执行前必须解析并校验，执行时按当前用户做权限判断。
