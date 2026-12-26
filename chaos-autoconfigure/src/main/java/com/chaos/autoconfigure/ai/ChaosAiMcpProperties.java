package com.chaos.autoconfigure.ai;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * MCP 配置：{@code server} 把本系统的工具开放给外部 AI 客户端，{@code clients} 引入外部 MCP 服务的工具。
 *
 * @author Michael
 * @since 4.4.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.ai.mcp")
public class ChaosAiMcpProperties {

    /**
     * MCP 服务端。
     */
    @Valid
    @NotNull
    private Server server = new Server();

    /**
     * 外部 MCP 服务，key 为连接名称，同时作为工具名前缀 {@code <名称>_<工具名>}。
     */
    @NotNull
    private Map<String, @Valid Client> clients = new LinkedHashMap<>();

    public Server getServer() {
        return server;
    }

    public void setServer(Server server) {
        this.server = server == null ? new Server() : server;
    }

    public Map<String, @Valid Client> getClients() {
        return clients;
    }

    public void setClients(Map<String, Client> clients) {
        this.clients = clients == null ? new LinkedHashMap<>() : clients;
    }

    /**
     * MCP 服务端。请求必须带有本系统签发的访问令牌，工具以该用户的身份执行。
     */
    public static class Server {

        /**
         * 是否启用。
         */
        private boolean enabled;

        /**
         * 请求路径。
         */
        @NotBlank
        private String path = "/mcp";

        /**
         * 服务名称，默认取 {@code spring.application.name}。
         */
        private String name;

        /**
         * 服务版本。
         */
        @NotBlank
        private String version = "1.0.0";

        /**
         * 开放的工具名称，必须逐个列出，不支持 {@code *}，避免新增工具时被意外开放。
         * 需要确认的工具不会直接执行，由发起人在业务系统内通过 {@code ToolConfirmations} 确认。
         */
        private List<String> tools = new ArrayList<>();

        /**
         * 允许的浏览器来源。默认拒绝所有带 {@code Origin} 头的请求，桌面与服务端客户端不受影响。
         */
        private List<String> allowedOrigins = new ArrayList<>();

        /**
         * 单个工具结果的最大字符数，超出截断。
         */
        @Positive
        private int maxResultChars = 20_000;

        /**
         * 待确认调用的有效期。
         */
        @NotNull
        private Duration confirmationTtl = Duration.ofMinutes(10);

        /**
         * 待确认调用的 Redis key 前缀。
         */
        @NotBlank
        private String confirmationKeyPrefix = "chaos:ai:confirmation:";

        /**
         * 用户确认接口的路径，例如 {@code /api/order/admin/tool-confirmations}；为空时不提供，由业务自己实现。
         */
        private String confirmationPath;

        /**
         * 代表用户持有令牌的客户端（智能体平台）。它们可以调用工具，但不能调用确认接口；
         * 配置了 {@code confirmation-path} 时必填。
         */
        private List<String> delegatedClients = new ArrayList<>();

        /**
         * 允许连接的客户端，为空时不限制；生产环境为空会拒绝启动，确实要对任意客户端开放时具名放行
         * {@code ai-mcp-any-client}。
         */
        private List<String> allowedClients = new ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }

        public List<String> getTools() {
            return tools;
        }

        public void setTools(List<String> tools) {
            this.tools = tools == null ? new ArrayList<>() : tools;
        }

        public List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins == null ? new ArrayList<>() : allowedOrigins;
        }

        public int getMaxResultChars() {
            return maxResultChars;
        }

        public void setMaxResultChars(int maxResultChars) {
            this.maxResultChars = maxResultChars;
        }

        public Duration getConfirmationTtl() {
            return confirmationTtl;
        }

        public void setConfirmationTtl(Duration confirmationTtl) {
            this.confirmationTtl = confirmationTtl;
        }

        public String getConfirmationPath() {
            return confirmationPath;
        }

        public void setConfirmationPath(String confirmationPath) {
            this.confirmationPath = confirmationPath;
        }

        public List<String> getDelegatedClients() {
            return delegatedClients;
        }

        public void setDelegatedClients(List<String> delegatedClients) {
            this.delegatedClients = delegatedClients == null ? new ArrayList<>() : delegatedClients;
        }

        public List<String> getAllowedClients() {
            return allowedClients;
        }

        public void setAllowedClients(List<String> allowedClients) {
            this.allowedClients = allowedClients == null ? new ArrayList<>() : allowedClients;
        }

        public String getConfirmationKeyPrefix() {
            return confirmationKeyPrefix;
        }

        public void setConfirmationKeyPrefix(String confirmationKeyPrefix) {
            this.confirmationKeyPrefix = confirmationKeyPrefix;
        }
    }

    /**
     * 外部 MCP 服务。启动时连接并读取工具，连接失败或缺少工具时启动失败。
     */
    public static class Client {

        /**
         * Streamable HTTP 地址，例如 {@code https://mcp.example.com/mcp}。
         */
        @NotNull
        private URI url;

        /**
         * 请求头，用于鉴权。不会转发当前用户的令牌。
         */
        private Map<String, String> headers = new LinkedHashMap<>();

        /**
         * 引入的工具，使用外部服务中的名称。
         */
        @NotEmpty
        private List<String> tools = new ArrayList<>();

        /**
         * 免用户确认的工具，应只包含只读工具；其余工具每次执行都需要确认。
         */
        private List<String> trustedTools = new ArrayList<>();

        /**
         * 连接超时。
         */
        @NotNull
        private Duration connectTimeout = Duration.ofSeconds(10);

        /**
         * 单次请求超时。
         */
        @NotNull
        private Duration requestTimeout = Duration.ofSeconds(30);

        public URI getUrl() {
            return url;
        }

        public void setUrl(URI url) {
            this.url = url;
        }

        public Map<String, String> getHeaders() {
            return headers;
        }

        public void setHeaders(Map<String, String> headers) {
            this.headers = headers == null ? new LinkedHashMap<>() : headers;
        }

        public List<String> getTools() {
            return tools;
        }

        public void setTools(List<String> tools) {
            this.tools = tools == null ? new ArrayList<>() : tools;
        }

        public List<String> getTrustedTools() {
            return trustedTools;
        }

        public void setTrustedTools(List<String> trustedTools) {
            this.trustedTools = trustedTools == null ? new ArrayList<>() : trustedTools;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getRequestTimeout() {
            return requestTimeout;
        }

        public void setRequestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
        }
    }
}
