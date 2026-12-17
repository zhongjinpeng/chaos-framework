package com.chaos.http.client;

/**
 * 跨服务内部 HTTP 客户端共用强类型配置基类，供各业务服务通过 {@code @ConfigurationProperties} 派生绑定。
 *
 * <p>集中定义目标适配器类型、固定基础地址、调用方身份、OAuth2 客户端凭据、连接/读取超时与响应体字节上限，
 * 避免业务服务在多处重复定义相同的属性类或散落 {@code @Value}。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class ServiceClientProperties {

    /**
     * 远程适配器实现类型，默认 {@code http-exchange}。
     */
    private String type = "http-exchange";

    /**
     * 下游服务内部 API 固定根地址，不包含具体业务路径。
     */
    private String baseUrl = "";

    /**
     * 调用方服务身份标识（例如 {@code lims}、{@code report}）。
     */
    private String caller = "";

    /**
     * OAuth2 授权服务根地址，用于客户端凭证模式申请服务令牌。
     */
    private String authBase = "";

    /**
     * OAuth2 服务客户端标识。
     */
    private String clientId = "";

    /**
     * OAuth2 服务客户端密钥；为空时允许按策略回退为当前请求 Bearer 令牌透传。
     */
    private String clientSecret = "";

    /**
     * 允许读取的最大响应体字节数，默认 {@value ServiceHttpDefaults#MAX_RESPONSE_BYTES} 字节（1 MiB）。
     */
    private int maxResponseBytes = ServiceHttpDefaults.MAX_RESPONSE_BYTES;

    /**
     * HTTP 连接超时毫秒数，默认 {@value ServiceHttpDefaults#CONNECT_TIMEOUT_MILLIS} 毫秒。
     */
    private int connectTimeoutMillis = ServiceHttpDefaults.CONNECT_TIMEOUT_MILLIS;

    /**
     * HTTP 读取超时毫秒数，默认 15000 毫秒。
     */
    private int readTimeoutMillis = 15_000;

    /**
     * 获取远程适配器类型。
     *
     * @return 适配器实现类型标识，默认 {@code http-exchange}
     */
    public String getType() {
        return type;
    }

    /**
     * 设置远程适配器类型。
     *
     * @param type 适配器实现类型标识
     */
    public void setType(String type) {
        this.type = type;
    }

    /**
     * 获取下游服务固定根地址。
     *
     * @return 下游服务基础 URL
     */
    public String getBaseUrl() {
        return baseUrl;
    }

    /**
     * 设置下游服务固定根地址。
     *
     * @param baseUrl 下游服务基础 URL
     */
    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    /**
     * 获取调用方服务身份标识。
     *
     * @return 调用方服务名称
     */
    public String getCaller() {
        return caller;
    }

    /**
     * 设置调用方服务身份标识。
     *
     * @param caller 调用方服务名称
     */
    public void setCaller(String caller) {
        this.caller = caller;
    }

    /**
     * 获取授权服务根地址。
     *
     * @return OAuth2 授权服务基础 URL；未配置时为空字符串
     */
    public String getAuthBase() {
        return authBase;
    }

    /**
     * 设置授权服务根地址。
     *
     * @param authBase OAuth2 授权服务基础 URL
     */
    public void setAuthBase(String authBase) {
        this.authBase = authBase;
    }

    /**
     * 获取 OAuth2 服务客户端标识。
     *
     * @return 服务间调用客户端 ID
     */
    public String getClientId() {
        return clientId;
    }

    /**
     * 设置 OAuth2 服务客户端标识。
     *
     * @param clientId 服务间调用客户端 ID
     */
    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    /**
     * 获取 OAuth2 服务客户端密钥。
     *
     * @return 客户端密钥；未配置时为空字符串
     */
    public String getClientSecret() {
        return clientSecret;
    }

    /**
     * 设置 OAuth2 服务客户端密钥。
     *
     * @param clientSecret 客户端密钥
     */
    public void setClientSecret(String clientSecret) {
        this.clientSecret = clientSecret;
    }

    /**
     * 获取允许的最大响应体字节数。
     *
     * @return 最大响应体字节数（正整数）
     */
    public int getMaxResponseBytes() {
        return maxResponseBytes;
    }

    /**
     * 设置允许的最大响应体字节数。
     *
     * @param maxResponseBytes 最大响应体字节数（正整数）
     */
    public void setMaxResponseBytes(int maxResponseBytes) {
        this.maxResponseBytes = maxResponseBytes;
    }

    /**
     * 获取 HTTP 连接超时毫秒数。
     *
     * @return 连接超时毫秒数
     */
    public int getConnectTimeoutMillis() {
        return connectTimeoutMillis;
    }

    /**
     * 设置 HTTP 连接超时毫秒数。
     *
     * @param connectTimeoutMillis 连接超时毫秒数
     */
    public void setConnectTimeoutMillis(int connectTimeoutMillis) {
        this.connectTimeoutMillis = connectTimeoutMillis;
    }

    /**
     * 获取 HTTP 读取超时毫秒数。
     *
     * @return 读取超时毫秒数
     */
    public int getReadTimeoutMillis() {
        return readTimeoutMillis;
    }

    /**
     * 设置 HTTP 读取超时毫秒数。
     *
     * @param readTimeoutMillis 读取超时毫秒数
     */
    public void setReadTimeoutMillis(int readTimeoutMillis) {
        this.readTimeoutMillis = readTimeoutMillis;
    }

    /**
     * 判断是否已配置非空的服务客户端密钥。
     *
     * @return 已配置非空白密钥时返回 {@code true}，否则返回 {@code false}
     */
    public boolean hasClientSecret() {
        return clientSecret != null && !clientSecret.isBlank();
    }
}
