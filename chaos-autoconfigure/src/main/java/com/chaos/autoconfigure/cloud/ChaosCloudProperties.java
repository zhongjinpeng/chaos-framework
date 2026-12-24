package com.chaos.autoconfigure.cloud;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Spring Cloud 与跨服务调用自动装配配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.cloud")
public class ChaosCloudProperties {

    /**
     * OpenFeign 客户端适配配置。
     */
    @Valid
    @NotNull(message = "chaos.cloud.feign must not be null")
    private Feign feign = new Feign();

    /**
     * {@code @LoadBalanced WebClient.Builder} 配置（WebFlux 服务）。
     */
    @Valid
    @NotNull(message = "chaos.cloud.web-client must not be null")
    private WebClient webClient = new WebClient();

    /**
     * 服务间调用令牌配置，作用于 OpenFeign、{@code ServiceRestClients} 与 WebFlux 的 {@code @LoadBalanced WebClient.Builder}。
     */
    @Valid
    @NotNull(message = "chaos.cloud.service-token must not be null")
    private ServiceToken serviceToken = new ServiceToken();

    public Feign getFeign() {
        return feign;
    }

    public void setFeign(Feign feign) {
        this.feign = feign == null ? new Feign() : feign;
    }

    public WebClient getWebClient() {
        return webClient;
    }

    public void setWebClient(WebClient webClient) {
        this.webClient = webClient == null ? new WebClient() : webClient;
    }

    public ServiceToken getServiceToken() {
        return serviceToken;
    }

    public void setServiceToken(ServiceToken serviceToken) {
        this.serviceToken = serviceToken == null ? new ServiceToken() : serviceToken;
    }

    /**
     * OpenFeign 适配配置。
     */
    public static class Feign {

        /**
         * 是否自动解包服务端 Result/ApiResult 信封，并在业务错误码非成功时翻译为 BizException。
         */
        private boolean unwrapResult = true;

        /**
         * 除服务发现目标外，还允许接收身份请求头（X-User-Id、X-Tenant-Id）的目标主机，对 Feign 客户端和
         * ServiceRestClients 创建的客户端同时生效。主机名不含端口；以 . 开头表示域名后缀，例如 .corp.example.com。
         * @FeignClient(url = ...) 指向的其他地址只带链路请求头；ServiceRestClients 另外把不含 . 的主机名、
         * .svc / .svc.cluster.local 域名和回环、私有网段 IP 视为服务发现目标。
         */
        private java.util.List<String> identityHeaderHosts = new java.util.ArrayList<>();

        public java.util.List<String> getIdentityHeaderHosts() {
            return identityHeaderHosts;
        }

        public void setIdentityHeaderHosts(java.util.List<String> identityHeaderHosts) {
            this.identityHeaderHosts = identityHeaderHosts == null ? new java.util.ArrayList<>() : identityHeaderHosts;
        }

        public boolean isUnwrapResult() {
            return unwrapResult;
        }

        public void setUnwrapResult(boolean unwrapResult) {
            this.unwrapResult = unwrapResult;
        }
    }

    /**
     * 服务间调用令牌模式。
     */
    public enum ServiceTokenMode {
        /** 不附加令牌。 */
        NONE,
        /** 透传当前请求已认证的用户令牌。 */
        RELAY,
        /** 以本服务身份申请 {@code client_credentials} 令牌。 */
        CLIENT_CREDENTIALS
    }

    /**
     * 服务间调用令牌配置。
     */
    public static class ServiceToken {

        /**
         * 令牌模式：{@code none} 不附加；{@code relay} 透传当前用户令牌；{@code client-credentials} 申请本服务令牌。
         */
        @NotNull(message = "chaos.cloud.service-token.mode must not be null")
        private ServiceTokenMode mode = ServiceTokenMode.NONE;

        /**
         * 授权服务地址（不含 {@code /oauth2/token}），{@code client-credentials} 模式必填。
         */
        private String authServerUrl = "";

        /**
         * 服务客户端标识，{@code client-credentials} 模式必填。
         */
        private String clientId = "";

        /**
         * 服务客户端密钥，{@code client-credentials} 模式必填，应通过环境变量注入。
         */
        private String clientSecret = "";

        /**
         * 申请的 OAuth2 scope，多个以空格分隔；为空时由授权服务决定。
         */
        private String scope = "";

        public ServiceTokenMode getMode() {
            return mode;
        }

        public void setMode(ServiceTokenMode mode) {
            this.mode = mode;
        }

        public String getAuthServerUrl() {
            return authServerUrl;
        }

        public void setAuthServerUrl(String authServerUrl) {
            this.authServerUrl = authServerUrl == null ? "" : authServerUrl.trim();
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId == null ? "" : clientId.trim();
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret == null ? "" : clientSecret;
        }

        public String getScope() {
            return scope;
        }

        public void setScope(String scope) {
            this.scope = scope == null ? "" : scope.trim();
        }
    }

    /**
     * WebFlux 出站 {@code WebClient} 配置。
     */
    public static class WebClient {

        /**
         * 存在 Spring Cloud LoadBalancer 时是否自动提供带链路透传、服务令牌与熔断治理的
         * {@code @LoadBalanced WebClient.Builder}（Bean 名 {@code loadBalancedWebClientBuilder}）。
         */
        private boolean loadBalanced = true;

        public boolean isLoadBalanced() {
            return loadBalanced;
        }

        public void setLoadBalanced(boolean loadBalanced) {
            this.loadBalanced = loadBalanced;
        }
    }
}
