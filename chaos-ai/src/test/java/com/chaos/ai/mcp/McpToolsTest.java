package com.chaos.ai.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.ai.support.InMemoryToolConfirmationStore;
import com.chaos.ai.support.ToolCallEvent;
import com.chaos.ai.support.ToolConfirmations;
import com.chaos.ai.support.ToolInvoker;
import com.chaos.ai.tool.AiTool;
import com.chaos.ai.tool.AnnotatedTools;
import com.chaos.ai.tool.ToolArgumentException;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.ai.tool.ToolRegistry;
import com.chaos.core.context.RequestContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 用真实 Servlet 容器验证 MCP 服务端与客户端互通、用户上下文、确认与来源校验。
 */
class McpToolsTest {

    @TempDir
    Path directory;

    private final List<ToolCallEvent> events = new CopyOnWriteArrayList<>();
    private final Tools tools = new Tools();
    private Tomcat tomcat;
    private ToolConfirmations confirmations;
    private URI url;

    static class Tools {

        final List<String> cancelled = new CopyOnWriteArrayList<>();

        @AiTool(description = "当前用户")
        public String whoami() {
            return RequestContext.tenantId() + "/" + RequestContext.userId();
        }

        @AiTool(description = "取消订单", confirm = true, check = "checkCancel")
        public String cancel(String orderNo) {
            cancelled.add(orderNo + " by " + RequestContext.userId());
            return "cancelled";
        }

        public void checkCancel(String orderNo) {
            if (orderNo.isBlank()) {
                throw new ToolArgumentException("orderNo 不能为空");
            }
        }

        @AiTool(description = "失败")
        public String broken() {
            throw new IllegalStateException("jdbc:secret");
        }
    }

    @BeforeEach
    void start() throws Exception {
        List<ToolCallback> callbacks = AnnotatedTools.from(tools);
        ToolInvoker invoker = new ToolInvoker(List.of(events::add), 1000, Clock.systemUTC());
        confirmations = new ToolConfirmations(new InMemoryToolConfirmationStore(Clock.systemUTC()),
                ToolRegistry.of(callbacks), invoker, Duration.ofMinutes(5), Clock.systemUTC());
        McpToolServer server = new McpToolServer("test", "1", "/mcp", List.of("https://console.example.com"),
                invoker, confirmations, () -> RequestContext.userId() != null && !RequestContext.userId().isBlank());
        server.addTools(callbacks);

        tomcat = new Tomcat();
        tomcat.setBaseDir(directory.toString());
        tomcat.setPort(0);
        Context context = tomcat.addContext("", new File(directory.toString()).getAbsolutePath());
        Tomcat.addServlet(context, "mcp", server).setAsyncSupported(true);
        context.addServletMappingDecoded("/mcp", "mcp");
        FilterDef definition = new FilterDef();
        definition.setFilterName("user");
        definition.setAsyncSupported("true");
        definition.setFilter(new UserFilter());
        context.addFilterDef(definition);
        FilterMap mapping = new FilterMap();
        mapping.setFilterName("user");
        mapping.addURLPattern("/*");
        context.addFilterMap(mapping);
        tomcat.start();
        url = URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/mcp");
    }

    @AfterEach
    void stop() throws Exception {
        RequestContext.clear();
        tomcat.stop();
        tomcat.destroy();
    }

    @Test
    void remoteToolsShouldRunAsTheAuthenticatedUserAndHideInternalErrors() {
        try (McpRemoteTools remote = remote("alice", List.of("whoami", "broken"), Set.of("whoami"))) {
            Map<String, ToolCallback> loaded = byName(remote);
            assertThat(loaded).containsOnlyKeys("crm_whoami", "crm_broken");
            assertThat(loaded.get("crm_whoami").requiresConfirmation()).isFalse();
            assertThat(loaded.get("crm_broken").requiresConfirmation()).isTrue();

            assertThat(loaded.get("crm_whoami").call("{}")).isEqualTo("t1/alice");
            assertThat(loaded.get("crm_broken").call("{}")).contains("tool execution failed")
                    .doesNotContain("secret");
        }
        assertThat(events).extracting(ToolCallEvent::outcome)
                .containsExactly(ToolCallEvent.Outcome.SUCCESS, ToolCallEvent.Outcome.FAILURE);
        assertThat(events).allMatch(event -> "alice".equals(event.userId()) && "t1".equals(event.tenantId()));
    }

    @Test
    void confirmableToolShouldOnlyRunOnceAfterTheSameUserApproves() {
        String id;
        try (McpRemoteTools remote = remote("alice", List.of("cancel"), Set.of())) {
            String reply = byName(remote).get("crm_cancel").call("{\"orderNo\":\"A1\"}");
            assertThat(reply).contains("Not executed yet");
            id = reply.replaceAll("(?s).*Confirmation id: ([0-9a-f-]+).*", "$1");
        }
        assertThat(tools.cancelled).isEmpty();

        user("bob");
        assertThat(confirmations.find(id)).isEmpty();
        assertThatThrownBy(() -> confirmations.approve(id)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> confirmations.reject(id)).isInstanceOf(NoSuchElementException.class);

        user("alice");
        assertThat(confirmations.find(id)).hasValueSatisfying(
                pending -> assertThat(pending.argumentsJson()).contains("A1"));
        assertThat(confirmations.approve(id).text()).isEqualTo("cancelled");
        assertThatThrownBy(() -> confirmations.approve(id)).isInstanceOf(NoSuchElementException.class);
        assertThat(tools.cancelled).containsExactly("A1 by alice");
        assertThat(events).extracting(ToolCallEvent::outcome)
                .containsExactly(ToolCallEvent.Outcome.PENDING, ToolCallEvent.Outcome.SUCCESS);
    }

    @Test
    void invalidCallsShouldBeRefusedBeforeAskingTheUser() {
        try (McpRemoteTools alice = remote("alice", List.of("cancel"), Set.of())) {
            McpRemoteTools.RemoteResult missing = alice.invoke("cancel", "{}");
            assertThat(missing.error()).isTrue();
            assertThat(missing.confirmationId()).isNull();
            assertThat(missing.text()).contains("orderNo");
            McpRemoteTools.RemoteResult blank = alice.invoke("cancel", "{\"orderNo\":\" \"}");
            assertThat(blank.confirmationId()).isNull();
            assertThat(blank.text()).isEqualTo("orderNo 不能为空");
        }
        // 缺少必填参数时 SDK 按 Schema 直接拒绝，不经过工具
        assertThat(events).extracting(ToolCallEvent::outcome).as("没有登记确认")
                .containsExactly(ToolCallEvent.Outcome.FAILURE);
    }

    @Test
    void callerShouldReadTheOutcomeOfItsOwnConfirmation() {
        try (McpRemoteTools alice = remote("alice", List.of("whoami", "cancel", "missing"), Set.of());
                McpRemoteTools bob = remote("bob", List.of("whoami"), Set.of())) {
            assertThat(alice.availableSpecs()).extracting(spec -> spec.name())
                    .containsExactlyInAnyOrder("whoami", "cancel");
            assertThat(alice.invoke("whoami", "{}").confirmationId()).isNull();
            String rejected = alice.invoke("cancel", "{\"orderNo\":\"A1\"}").confirmationId();
            String approved = alice.invoke("cancel", "{\"orderNo\":\"A2\"}").confirmationId();
            assertThat(status(alice, approved)).isEqualTo("PENDING");
            assertThat(status(bob, approved)).isEqualTo("EXPIRED");

            user("alice");
            confirmations.reject(rejected);
            confirmations.approve(approved);
            assertThat(status(alice, rejected)).isEqualTo("REJECTED");
            assertThat(status(alice, approved)).isEqualTo("SUCCEEDED");
            assertThat(status(bob, approved)).as("处理后其他用户仍查不到").isEqualTo("EXPIRED");
        }
        assertThat(tools.cancelled).containsExactly("A2 by alice");
    }

    private static Object status(McpRemoteTools remote, String id) {
        return remote.invoke(McpToolServer.CONFIRMATION_STATUS_TOOL, "{\"id\":\"" + id + "\"}").structured()
                .get("status");
    }

    @Test
    void unauthenticatedAndForeignOriginRequestsShouldBeRejected() throws Exception {
        assertThat(post(null, null)).isEqualTo(401);
        assertThat(post("alice", "https://evil.example.com")).isEqualTo(403);
        assertThat(post("alice", "https://console.example.com")).isEqualTo(200);
        assertThat(post("alice", null)).isEqualTo(200);
    }

    @Test
    void missingRemoteToolAndUnreachableServerShouldFailClearly() {
        try (McpRemoteTools remote = remote("alice", List.of("nope"), Set.of())) {
            assertThatThrownBy(remote::tools).hasMessageContaining("has no tool 'nope'").hasMessageContaining("whoami");
        }
        try (McpRemoteTools remote = remote(null, List.of("whoami"), Set.of())) {
            assertThatThrownBy(remote::tools).hasMessageContaining("cannot load tools from MCP server 'crm'");
        }
        assertThatThrownBy(() -> options(List.of("a"), Set.of("b"))).isInstanceOf(IllegalArgumentException.class);
    }

    private int post(String user, String origin) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(url)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"));
        if (user != null) {
            builder.header("X-Test-User", user);
        }
        if (origin != null) {
            builder.header("Origin", origin);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
        }
    }

    private McpRemoteTools remote(String user, List<String> names, Set<String> trusted) {
        return new McpRemoteTools(options(names, trusted), () -> user == null ? Map.of() : Map.of("X-Test-User", user));
    }

    private McpRemoteTools.Options options(List<String> names, Set<String> trusted) {
        return new McpRemoteTools.Options("crm", url, names, trusted, Duration.ofSeconds(2), Duration.ofSeconds(5));
    }

    private static Map<String, ToolCallback> byName(McpRemoteTools remote) {
        return remote.tools().stream().collect(java.util.stream.Collectors.toMap(tool -> tool.spec().name(), tool -> tool));
    }

    private static void user(String userId) {
        RequestContext.setTenantId("t1");
        RequestContext.setUserId(userId);
    }

    private static final class UserFilter extends HttpFilter {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws java.io.IOException, jakarta.servlet.ServletException {
            try {
                if (request.getHeader("X-Test-User") != null) {
                    user(request.getHeader("X-Test-User"));
                }
                chain.doFilter(request, response);
            } finally {
                RequestContext.clear();
            }
        }
    }
}
