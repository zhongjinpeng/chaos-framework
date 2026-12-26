package com.chaos.autoconfigure.ai;

import com.chaos.ai.mcp.McpRemoteTools;
import com.chaos.ai.mcp.McpToolServer;
import com.chaos.ai.redis.RedisToolConfirmationStore;
import com.chaos.ai.support.InMemoryToolConfirmationStore;
import com.chaos.ai.support.ToolCallListener;
import com.chaos.ai.support.ToolConfirmationStore;
import com.chaos.ai.support.ToolConfirmations;
import com.chaos.ai.support.ToolInvoker;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.ai.tool.ToolRegistry;
import com.chaos.ai.tool.ToolSource;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.security.auth.SecurityUtils;
import com.chaos.web.ai.ToolConfirmationController;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;

/**
 * MCP 自动装配，需要额外引入 {@code io.modelcontextprotocol.sdk:mcp}。
 *
 * <ul>
 *     <li>{@code chaos.ai.mcp.server.enabled=true}：以当前登录用户的身份向外部 AI 客户端开放 {@code tools} 列出的工具。</li>
 *     <li>{@code chaos.ai.mcp.clients.*}：引入外部 MCP 服务的工具，供助手使用。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.4.0
 */
@AutoConfiguration(afterName = {
        "com.chaos.autoconfigure.ai.ChaosAiAutoConfiguration",
        "com.chaos.autoconfigure.security.ChaosSecurityAutoConfiguration",
        "org.redisson.spring.starter.RedissonAutoConfigurationV4",
        "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration"
})
@EnableConfigurationProperties(ChaosAiMcpProperties.class)
@ConditionalOnClass(name = {"com.chaos.ai.mcp.McpToolServer", "io.modelcontextprotocol.server.McpServer",
        "tools.jackson.databind.json.JsonMapper"})
public class ChaosAiMcpAutoConfiguration {

    private static final String SERVER_PREFIX = "chaos.ai.mcp.server";

    /**
     * 外部 MCP 服务的工具。
     */
    @Bean
    @ConditionalOnMissingBean
    McpConnections chaosAiMcpConnections(ChaosAiMcpProperties properties) {
        List<McpRemoteTools> connections = new ArrayList<>();
        properties.getClients().forEach((name, client) -> {
            try {
                Map<String, String> headers = Map.copyOf(client.getHeaders());
                connections.add(new McpRemoteTools(new McpRemoteTools.Options(name, client.getUrl(), client.getTools(),
                        Set.copyOf(client.getTrustedTools()), client.getConnectTimeout(), client.getRequestTimeout()),
                        () -> headers));
            } catch (IllegalArgumentException e) {
                throw ChaosChatModelsFactory.invalid("chaos.ai.mcp.clients." + name + " 配置无效", e.getMessage(),
                        "检查连接名称、url、tools 与 trusted-tools");
            }
        });
        return new McpConnections(connections);
    }

    /**
     * 启动时连接外部服务，地址、凭证或工具名称有误时启动失败，而不是等到对话时才发现；生产环境禁止明文发送凭证。
     */
    @Bean
    SmartInitializingSingleton chaosAiMcpClientVerifier(ChaosAiMcpProperties properties, ToolRegistry toolRegistry,
                                                        Environment environment) {
        return () -> {
            if (properties.getClients().isEmpty()) {
                return;
            }
            if (ProductionSafety.isProductionEnvironment(environment)) {
                ProductionSafety.report(environment, properties.getClients().entrySet().stream()
                        .filter(entry -> "http".equalsIgnoreCase(entry.getValue().getUrl().getScheme())
                                && !entry.getValue().getHeaders().isEmpty()
                                && !ChaosAiAutoConfiguration.isInternalHost(entry.getValue().getUrl().getHost()))
                        .map(entry -> "chaos-ai: chaos.ai.mcp.clients." + entry.getKey()
                                + " 通过明文 HTTP 向公网发送请求头中的凭证，请改用 https 地址")
                        .toList());
            }
            try {
                toolRegistry.all();
            } catch (IllegalStateException | IllegalArgumentException e) {
                throw ChaosChatModelsFactory.invalid("外部 MCP 工具不可用", e.getMessage(),
                        "检查 chaos.ai.mcp.clients 的 url、headers 与 tools；外部服务长期不可用时先移除该连接");
            }
        };
    }

    /**
     * 外部 MCP 连接，容器关闭时断开。
     */
    static final class McpConnections implements ToolSource, AutoCloseable {

        private final List<McpRemoteTools> connections;

        McpConnections(List<McpRemoteTools> connections) {
            this.connections = List.copyOf(connections);
        }

        @Override
        public List<ToolCallback> tools() {
            return connections.stream().flatMap(connection -> connection.tools().stream()).toList();
        }

        @Override
        public void close() {
            connections.forEach(McpRemoteTools::close);
        }
    }

    /**
     * 存在 {@code RedissonClient} 时用 Redis 保存待确认调用。
     *
     * <p>内部配置类之间没有固定的处理顺序，必须声明排在进程内实现之前，否则会被它顶替。
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.redisson.api.RedissonClient")
    @ConditionalOnBean(type = "org.redisson.api.RedissonClient")
    @ConditionalOnProperty(prefix = SERVER_PREFIX, name = "enabled", havingValue = "true")
    static class RedisConfirmationConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ToolConfirmationStore chaosAiToolConfirmationStore(RedissonClient redissonClient,
                                                           ChaosAiMcpProperties properties) {
            return new RedisToolConfirmationStore(redissonClient, properties.getServer().getConfirmationKeyPrefix());
        }
    }

    /**
     * 没有 Redis 时的进程内存储，只适用于单实例开发环境。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = SERVER_PREFIX, name = "enabled", havingValue = "true")
    static class InMemoryConfirmationConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ToolConfirmationStore chaosAiToolConfirmationStore(ObjectProvider<Clock> clock) {
            return new InMemoryToolConfirmationStore(clock.getIfAvailable(Clock::systemUTC));
        }
    }

    /**
     * MCP 服务端。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "com.chaos.security.auth.SecurityUtils")
    @ConditionalOnProperty(prefix = SERVER_PREFIX, name = "enabled", havingValue = "true")
    static class ServerConfiguration {

        /** 对外开放给任意客户端时，在 {@code chaos.production-safety.allowed-unsafe-defaults} 里用的名称。 */
        private static final String ANY_CLIENT = "ai-mcp-any-client";

        @Bean
        @ConditionalOnMissingBean
        ToolInvoker chaosAiToolInvoker(ObjectProvider<ToolCallListener> listeners, ChaosAiMcpProperties properties,
                                       ObjectProvider<Clock> clock) {
            return new ToolInvoker(listeners.orderedStream().toList(), properties.getServer().getMaxResultChars(),
                    clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        @ConditionalOnMissingBean
        ToolConfirmations chaosAiToolConfirmations(ToolConfirmationStore store, ToolRegistry toolRegistry,
                                                   ToolInvoker invoker, ChaosAiMcpProperties properties,
                                                   ObjectProvider<Clock> clock) {
            return new ToolConfirmations(store, toolRegistry, invoker, properties.getServer().getConfirmationTtl(),
                    clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        @ConditionalOnMissingBean
        McpToolServer chaosAiMcpToolServer(ChaosAiMcpProperties properties, ToolInvoker invoker,
                                           ToolConfirmations confirmations, Environment environment) {
            ChaosAiMcpProperties.Server server = properties.getServer();
            Set<String> allowedClients = server.getAllowedClients().stream()
                    .filter(client -> client != null && !client.isBlank()).map(String::trim)
                    .collect(Collectors.toUnmodifiableSet());
            if (allowedClients.isEmpty() && ProductionSafety.isProductionEnvironment(environment)
                    && !ProductionSafety.isAllowed(environment, ANY_CLIENT)) {
                ProductionSafety.report(environment, List.of("chaos.ai.mcp.server.allowed-clients 为空："
                        + "任何客户端签发的用户令牌都能连接 MCP 端点并批量调用工具，请填写允许连接的客户端 ID"
                        + "（放行名称：" + ANY_CLIENT + "）"));
            }
            String name = server.getName() == null
                    ? environment.getProperty("spring.application.name", "chaos-application") : server.getName();
            return new McpToolServer(name, server.getVersion(), server.getPath(), server.getAllowedOrigins(), invoker,
                    confirmations, () -> SecurityUtils.currentUser().isPresent()
                    && isAllowed(allowedClients, currentClient()));
        }

        /**
         * 用户确认接口，配置了 {@code confirmation-path} 时提供。
         */
        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = SERVER_PREFIX, name = "confirmation-path")
        ToolConfirmationController chaosAiToolConfirmationController(ToolConfirmations confirmations,
                                                                     ChaosAiMcpProperties properties) {
            List<String> delegated = properties.getServer().getDelegatedClients().stream()
                    .filter(client -> client != null && !client.isBlank()).toList();
            if (delegated.isEmpty()) {
                // 漏配时智能体平台可以批准自己发起的操作，确认形同虚设
                throw new IllegalStateException("chaos.ai.mcp.server.confirmation-path 需要同时配置 "
                        + "chaos.ai.mcp.server.delegated-clients：填写代表用户持有令牌的客户端 ID");
            }
            return new ToolConfirmationController(confirmations, () -> {
                String client = currentClient();
                // 认不出客户端时按代持处理，宁可拒绝也不放过
                return client == null || delegated.contains(client);
            });
        }

        private static boolean isAllowed(Set<String> allowedClients, String client) {
            return allowedClients.isEmpty() || client != null && allowedClients.contains(client);
        }

        /** 当前令牌签发给哪个客户端，取不到时为 {@code null}。 */
        private static String currentClient() {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            Object client = null;
            if (authentication instanceof AbstractOAuth2TokenAuthenticationToken<?> token) {
                client = token.getTokenAttributes().get("clientId");
                if (client == null) {
                    client = token.getTokenAttributes().get(OAuth2TokenIntrospectionClaimNames.CLIENT_ID);
                }
            }
            return client == null ? null : String.valueOf(client);
        }

        @Bean
        @ConditionalOnMissingBean(name = "chaosAiMcpServletRegistration")
        ServletRegistrationBean<McpToolServer> chaosAiMcpServletRegistration(McpToolServer server,
                                                                             ChaosAiMcpProperties properties) {
            ServletRegistrationBean<McpToolServer> registration = new ServletRegistrationBean<>(server,
                    properties.getServer().getPath());
            registration.setName("chaosAiMcpServlet");
            registration.setAsyncSupported(true);
            return registration;
        }

        /**
         * 工具 Bean 就绪后再开放；此时 Web 服务器还没有开始接收请求。
         */
        @Bean
        SmartInitializingSingleton chaosAiMcpServerInitializer(McpToolServer server, ToolRegistry toolRegistry,
                                                               ChaosAiMcpProperties properties, Environment environment,
                                                               ConfigurableListableBeanFactory beanFactory) {
            return () -> {
                List<String> names = properties.getServer().getTools();
                if (names.isEmpty() || names.contains("*")) {
                    throw ChaosChatModelsFactory.invalid("chaos.ai.mcp.server.tools 必须逐个列出开放的工具",
                            "当前为 " + names, "填写允许外部 AI 客户端调用的 @AiTool 名称");
                }
                List<ToolCallback> tools;
                try {
                    tools = toolRegistry.select(names);
                } catch (IllegalArgumentException | IllegalStateException e) {
                    throw ChaosChatModelsFactory.invalid("chaos.ai.mcp.server.tools 配置无效", e.getMessage(),
                            "检查名称是否与 @AiTool 的名称一致");
                }
                server.addTools(tools);
                if (ProductionSafety.isProductionEnvironment(environment)
                        && tools.stream().anyMatch(ToolCallback::requiresConfirmation)) {
                    ProductionSafety.checkUnsafeDefaultBeans(environment, beanFactory,
                            Map.of(InMemoryToolConfirmationStore.class.getName(),
                                    "chaos-ai: MCP 待确认调用保存在进程内，多实例时确认会找不到记录；"
                                            + "请引入 chaos-redis-starter"));
                }
            };
        }
    }
}
