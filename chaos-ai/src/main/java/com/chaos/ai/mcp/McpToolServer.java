package com.chaos.ai.mcp;

import com.chaos.ai.support.ToolConfirmation;
import com.chaos.ai.support.ToolConfirmationOutcome;
import com.chaos.ai.support.ToolConfirmations;
import com.chaos.ai.support.ToolInvoker;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.core.annotation.Beta;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * 以 MCP（Streamable HTTP，无状态）向外部 AI 客户端提供工具。
 *
 * <p>工具在请求线程上、以请求中已认证的用户身份执行，权限注解、租户与数据权限照常生效。需要确认的工具不会直接执行，
 * 而是登记到 {@link ToolConfirmations}，返回确认编号。带 {@code Origin} 头的浏览器请求只接受白名单来源，防止 DNS 重绑定。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public final class McpToolServer extends HttpServlet {

    private static final long serialVersionUID = 1L;

    /** 查询待确认调用结果的工具，供智能体在用户处理后继续；不执行任何操作。 */
    public static final String CONFIRMATION_STATUS_TOOL = "chaos_confirmation_status";

    /** 等待确认时 {@code structuredContent.status} 的值。 */
    public static final String PENDING_CONFIRMATION = "PENDING_CONFIRMATION";

    private static final String CHANNEL = "mcp";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final TypeReference<Map<String, Object>> SCHEMA = new TypeReference<>() {
    };

    private final transient HttpServletStatelessServerTransport transport;
    private final transient McpStatelessSyncServer server;
    private final transient ToolInvoker invoker;
    private final transient ToolConfirmations confirmations;
    private final transient BooleanSupplier authenticated;

    /**
     * @param name           服务名称
     * @param version        服务版本
     * @param endpoint       请求路径，例如 {@code /mcp}
     * @param allowedOrigins 允许的浏览器来源，空表示拒绝所有带 {@code Origin} 头的请求
     * @param invoker        工具执行器
     * @param confirmations  待确认调用
     * @param authenticated  当前请求是否已认证，未认证时返回 401
     */
    public McpToolServer(String name, String version, String endpoint, List<String> allowedOrigins,
                         ToolInvoker invoker, ToolConfirmations confirmations, BooleanSupplier authenticated) {
        this.invoker = Objects.requireNonNull(invoker, "invoker");
        this.confirmations = Objects.requireNonNull(confirmations, "confirmations");
        this.authenticated = Objects.requireNonNull(authenticated, "authenticated");
        this.transport = HttpServletStatelessServerTransport.builder()
                .messageEndpoint(endpoint)
                .securityValidator(DefaultServerTransportSecurityValidator.builder()
                        .allowedOrigins(allowedOrigins).build())
                .build();
        this.server = McpServer.sync(transport)
                .serverInfo(name, version)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                // 在请求线程上执行，安全上下文与租户等线程绑定的信息才可用
                .immediateExecution(true)
                .build();
    }

    /**
     * 开放工具。
     */
    public void addTools(Collection<? extends ToolCallback> tools) {
        for (ToolCallback tool : tools) {
            McpSchema.Tool definition = McpSchema.Tool.builder(tool.spec().name(),
                            MAPPER.readValue(tool.spec().parametersJsonSchema(), SCHEMA))
                    .description(tool.spec().description())
                    .build();
            server.addTool(new SyncToolSpecification(definition, (context, request) -> call(tool, request)));
        }
        if (tools.stream().anyMatch(ToolCallback::requiresConfirmation)) {
            McpSchema.Tool definition = McpSchema.Tool.builder(CONFIRMATION_STATUS_TOOL,
                            Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string")),
                                    "required", List.of("id")))
                    .description("Query the outcome of a pending confirmation. Read only.")
                    .build();
            server.addTool(new SyncToolSpecification(definition, (context, request) -> confirmationStatus(request)));
        }
    }

    private McpSchema.CallToolResult confirmationStatus(McpSchema.CallToolRequest request) {
        Object id = request.arguments() == null ? null : request.arguments().get("id");
        if (id == null || !authenticated.getAsBoolean()) {
            return result("id is required", true);
        }
        ToolConfirmationOutcome outcome = confirmations.outcome(String.valueOf(id));
        return McpSchema.CallToolResult.builder().addTextContent(outcome.status().name())
                .structuredContent(Map.of("status", outcome.status().name(), "text", outcome.text()))
                .isError(false).build();
    }

    private McpSchema.CallToolResult call(ToolCallback tool, McpSchema.CallToolRequest request) {
        String arguments = MAPPER.writeValueAsString(request.arguments() == null ? Map.of() : request.arguments());
        if (tool.requiresConfirmation()) {
            if (!authenticated.getAsBoolean()) {
                return result("this tool requires an authenticated user", true);
            }
            Optional<ToolInvoker.Result> refused = invoker.check(CHANNEL, tool, arguments);
            if (refused.isPresent()) {
                return result(refused.get().text(), true);
            }
            ToolConfirmation confirmation = confirmations.request(CHANNEL, tool, arguments);
            return McpSchema.CallToolResult.builder()
                    .addTextContent("Not executed yet. The user must approve this action in the business system. "
                            + "Confirmation id: " + confirmation.id() + ", expires at " + confirmation.expiresAt()
                            + ". Do not call the tool again for the same action.")
                    .structuredContent(Map.of("status", PENDING_CONFIRMATION, "confirmationId", confirmation.id(),
                            "expiresAt", confirmation.expiresAt().toString()))
                    .isError(false).build();
        }
        ToolInvoker.Result result = invoker.invoke(CHANNEL, tool, arguments);
        return result(result.text(), result.error());
    }

    private static McpSchema.CallToolResult result(String text, boolean error) {
        return McpSchema.CallToolResult.builder().addTextContent(text).isError(error).build();
    }

    @Override
    public void service(ServletRequest request, ServletResponse response) throws ServletException, IOException {
        if (!authenticated.getAsBoolean()) {
            ((HttpServletResponse) response).sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        transport.service(request, response);
    }

    @Override
    public void destroy() {
        server.close();
    }
}
