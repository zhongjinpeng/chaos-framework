package com.chaos.http.client;

import com.chaos.core.resilience.ResilienceRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * HTTP 客户端工厂：基于 JDK 21 连接池化 {@link HttpClient} 按超时组合复用 {@link RestTemplate}，强制禁用自动重定向。
 *
 * <p>认证头由调用方按请求设置，客户端本身不持有凭据；提供 {@link ResilienceRegistry} 时
 * 自动为新建客户端挂载断路器、并发舱壁与超时预算拦截器。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServiceHttpClients {

    private static final int MAX_CLIENTS = 32;

    private final RestTemplateBuilder builder;

    private final ResilienceRegistry resilienceRegistry;

    private final Map<String, RestTemplate> clients = new ConcurrentHashMap<>();

    /**
     * 注入 Spring Boot 的客户端构建器。
     *
     * @param builder 用于创建带自定义请求工厂的 {@link RestTemplate}
     */
    public ServiceHttpClients(RestTemplateBuilder builder) {
        this(builder, null);
    }

    /**
     * 注入构建器与可选的弹性策略注册中心。
     *
     * @param builder 用于创建带自定义请求工厂的 {@link RestTemplate}
     * @param resilienceRegistry 可选断路器与舱壁注册中心
     */
    public ServiceHttpClients(RestTemplateBuilder builder, ResilienceRegistry resilienceRegistry) {
        this.builder = Objects.requireNonNull(builder, "builder must not be null");
        this.resilienceRegistry = resilienceRegistry;
    }

    /**
     * 读取或创建指定超时组合的客户端。
     *
     * @param connectTimeoutMillis 连接超时毫秒数，必须为正数
     * @param readTimeoutMillis 读取超时毫秒数，必须为正数
     * @return 线程安全、连接池复用且禁止重定向的客户端
     */
    public RestTemplate forTimeouts(int connectTimeoutMillis, int readTimeoutMillis) {
        if (connectTimeoutMillis < 1 || readTimeoutMillis < 1) {
            throw new IllegalArgumentException("HTTP 超时必须为正数");
        }
        String key = connectTimeoutMillis + "x" + readTimeoutMillis;
        RestTemplate cached = clients.get(key);
        if (cached != null) {
            return cached;
        }
        if (clients.size() >= MAX_CLIENTS) {
            // 在 computeIfAbsent 外部清理，严禁在映射函数内部修改同一 ConcurrentHashMap 触发 Recursive update
            clients.clear();
        }
        return clients.computeIfAbsent(key, ignored -> create(connectTimeoutMillis, readTimeoutMillis));
    }

    private RestTemplate create(int connectTimeoutMillis, int readTimeoutMillis) {
        HttpClient jdkHttpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMillis))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdkHttpClient);
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMillis));
        RestTemplateBuilder configured = builder.requestFactory(() -> factory);
        if (resilienceRegistry != null) {
            configured = configured.additionalInterceptors(new ResilientHttpRequestInterceptor(resilienceRegistry));
        }
        return configured.build();
    }
}
