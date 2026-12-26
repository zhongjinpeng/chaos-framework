package com.chaos.ai.mcp;

import com.chaos.ai.ToolSpec;
import com.chaos.ai.tool.ToolArgumentException;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.ai.tool.ToolSource;
import com.chaos.core.annotation.Beta;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 把外部 MCP 服务的工具接入本系统的助手。
 *
 * <p>外部服务不可信：只引入 {@link Options#tools()} 列出的工具，默认每次执行都要用户确认，只有列入
 * {@link Options#trustedTools()} 的才免确认。工具定义在首次连接时读取一次，之后外部服务修改说明不会生效。
 * 当前用户的令牌不会转发给外部服务。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public final class McpRemoteTools implements ToolSource, AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(McpRemoteTools.class.getName());

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final TypeReference<Map<String, Object>> ARGUMENTS = new TypeReference<>() {
    };

    private static final String HEADERS = "chaos.headers";

    private final Options options;
    private final Supplier<Map<String, String>> headers;
    private McpSyncClient client;

    /**
     * @param options 连接参数
     * @param headers 每次请求附加的请求头，用于鉴权；可以返回会轮换的令牌。在发起调用的线程上求值，
     *                因此可以从线程绑定的上下文里取当前用户的令牌，多个用户共用一个连接也不会串
     */
    public McpRemoteTools(Options options, Supplier<Map<String, String>> headers) {
        this.options = Objects.requireNonNull(options, "options");
        this.headers = Objects.requireNonNull(headers, "headers");
    }

    /**
     * 连接并读取工具。
     *
     * @throws IllegalStateException 无法连接，或外部服务没有提供要求的工具
     */
    @Override
    public List<ToolCallback> tools() {
        Map<String, McpSchema.Tool> available = load();
        List<ToolCallback> tools = new ArrayList<>();
        for (String name : options.tools()) {
            McpSchema.Tool tool = available.get(name);
            if (tool == null) {
                throw new IllegalStateException("MCP server '" + options.name() + "' has no tool '" + name
                        + "', available: " + available.keySet());
            }
            tools.add(new RemoteTool(tool, !options.trustedTools().contains(name)));
        }
        return tools;
    }

    /**
     * 读取 {@link Options#tools()} 中外部服务当前提供的工具定义，使用外部服务中的原名；缺少的跳过，由调用方决定如何处理。
     * 供自行管理确认与重试的编排方使用，配合 {@link #invoke}。
     *
     * @throws IllegalStateException 无法连接
     * @since 4.4.0
     */
    public List<ToolSpec> availableSpecs() {
        Map<String, McpSchema.Tool> available = load();
        return options.tools().stream().filter(available::containsKey)
                .map(name -> spec(name, available.get(name))).toList();
    }

    private static ToolSpec spec(String name, McpSchema.Tool tool) {
        return new ToolSpec(name, tool.description() == null || tool.description().isBlank() ? tool.name()
                : tool.description(), MAPPER.writeValueAsString(tool.inputSchema()));
    }

    private Map<String, McpSchema.Tool> load() {
        Map<String, McpSchema.Tool> available = new LinkedHashMap<>();
        try {
            McpSyncClient current = client();
            String cursor = null;
            do {
                McpSchema.ListToolsResult page = cursor == null ? current.listTools() : current.listTools(cursor);
                page.tools().forEach(tool -> available.put(tool.name(), tool));
                cursor = page.nextCursor();
            } while (cursor != null && !cursor.isEmpty());
        } catch (RuntimeException e) {
            reset();
            throw new IllegalStateException("cannot load tools from MCP server '" + options.name() + "' at "
                    + options.url() + ": " + e.getMessage(), e);
        }
        return available;
    }

    /**
     * 直接调用一个外部工具，返回结构化结果。供自行管理确认与重试的编排方使用。
     *
     * @param toolName      外部服务中的工具名称
     * @param argumentsJson 参数（JSON 对象）
     * @throws ToolArgumentException 参数不是 JSON 对象
     * @since 4.4.0
     */
    public RemoteResult invoke(String toolName, String argumentsJson) {
        Map<String, Object> arguments;
        try {
            arguments = argumentsJson == null || argumentsJson.isBlank() ? Map.of()
                    : MAPPER.readValue(argumentsJson, ARGUMENTS);
        } catch (JacksonException e) {
            throw new ToolArgumentException("arguments must be a JSON object");
        }
        McpSchema.CallToolResult result;
        try {
            result = client().callTool(new McpSchema.CallToolRequest(toolName, arguments));
        } catch (McpError e) {
            // 对方正常应答了一个协议错误（没有这个工具、参数不符），连接仍可用，不影响共用它的其他调用
            throw e;
        } catch (RuntimeException e) {
            // 不自动重试：请求可能已经在外部执行。丢弃连接，下次调用重新建立会话
            reset();
            throw e;
        }
        StringBuilder text = new StringBuilder();
        for (McpSchema.Content content : result.content()) {
            if (content instanceof McpSchema.TextContent value) {
                text.append(text.isEmpty() ? "" : "\n").append(value.text());
            }
        }
        Map<String, Object> structured = result.structuredContent() == null ? Map.of()
                : MAPPER.convertValue(result.structuredContent(), ARGUMENTS);
        if (text.isEmpty() && !structured.isEmpty()) {
            text.append(MAPPER.writeValueAsString(structured));
        }
        return new RemoteResult(text.toString(), Boolean.TRUE.equals(result.isError()), structured);
    }

    /**
     * 外部工具的结果。
     *
     * @param text       文本
     * @param error      是否失败
     * @param structured 结构化内容，没有时为空
     * @since 4.4.0
     */
    public record RemoteResult(String text, boolean error, Map<String, Object> structured) {

        /** 等待用户在业务系统内确认时为确认编号，否则为 {@code null}。 */
        public String confirmationId() {
            return McpToolServer.PENDING_CONFIRMATION.equals(structured.get("status"))
                    ? String.valueOf(structured.get("confirmationId")) : null;
        }
    }

    private synchronized McpSyncClient client() {
        if (client == null) {
            String root = options.url().getScheme() + "://" + options.url().getRawAuthority();
            String path = options.url().getRawPath();
            HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(root)
                    .endpoint(path == null || path.isEmpty() ? "/mcp" : path)
                    .connectTimeout(options.connectTimeout())
                    .customizeClient(builder -> builder.followRedirects(HttpClient.Redirect.NEVER))
                    .httpRequestCustomizer((builder, method, uri, body, context) -> {
                        if (context.get(HEADERS) instanceof Map<?, ?> values) {
                            values.forEach((name, value) ->
                                    builder.setHeader(String.valueOf(name), String.valueOf(value)));
                        }
                    })
                    .build();
            McpSyncClient created = McpClient.sync(transport)
                    // 请求在 I/O 线程上发送，取不到调用线程的上下文，因此在发起时求值并随调用传递
                    .transportContextProvider(() -> McpTransportContext.create(
                            Map.of(HEADERS, Map.copyOf(headers.get()))))
                    .requestTimeout(options.requestTimeout())
                    .initializationTimeout(options.requestTimeout())
                    .clientInfo(new McpSchema.Implementation("chaos-ai", "1.0"))
                    .build();
            try {
                created.initialize();
            } catch (RuntimeException e) {
                created.close();
                throw e;
            }
            client = created;
        }
        return client;
    }

    private synchronized void reset() {
        if (client != null) {
            try {
                client.close();
            } catch (RuntimeException e) {
                LOGGER.log(System.Logger.Level.DEBUG, "failed to close MCP client", e);
            }
            client = null;
        }
    }

    @Override
    public void close() {
        reset();
    }

    /**
     * 连接参数。
     *
     * @param name           连接名称，同时作为工具名前缀：{@code <name>_<工具名>}，避免与本地工具重名
     * @param url            MCP 地址，例如 {@code https://mcp.example.com/mcp}
     * @param tools          引入的工具（外部服务中的名称）
     * @param trustedTools   免用户确认的工具，应只包含只读工具
     * @param connectTimeout 连接超时
     * @param requestTimeout 单次请求超时
     */
    public record Options(String name, URI url, List<String> tools, Set<String> trustedTools,
                          Duration connectTimeout, Duration requestTimeout) {

        public Options {
            if (name == null || !name.matches("[A-Za-z0-9-]{1,32}")) {
                throw new IllegalArgumentException("invalid MCP connection name: " + name);
            }
            Objects.requireNonNull(url, "url");
            if (!"http".equals(url.getScheme()) && !"https".equals(url.getScheme())) {
                throw new IllegalArgumentException("MCP url must be http or https: " + url);
            }
            tools = List.copyOf(tools);
            trustedTools = Set.copyOf(trustedTools);
            if (tools.isEmpty() || !tools.containsAll(trustedTools)) {
                throw new IllegalArgumentException("MCP connection '" + name
                        + "' must list its tools, and trustedTools must be a subset of tools");
            }
            Objects.requireNonNull(connectTimeout, "connectTimeout");
            Objects.requireNonNull(requestTimeout, "requestTimeout");
        }
    }

    private final class RemoteTool implements ToolCallback {

        private final String remoteName;
        private final ToolSpec spec;
        private final boolean confirm;

        private RemoteTool(McpSchema.Tool tool, boolean confirm) {
            this.remoteName = tool.name();
            this.confirm = confirm;
            this.spec = McpRemoteTools.spec(options.name() + "_" + tool.name(), tool);
        }

        @Override
        public ToolSpec spec() {
            return spec;
        }

        @Override
        public boolean requiresConfirmation() {
            return confirm;
        }

        @Override
        public String call(String argumentsJson) {
            RemoteResult result = invoke(remoteName, argumentsJson);
            return result.error() ? MAPPER.writeValueAsString(Map.of("error", result.text())) : result.text();
        }
    }
}
