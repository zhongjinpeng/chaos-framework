package com.chaos.http.client;

import com.chaos.core.resilience.ResilienceRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * HTTP 客户端工厂：基于 JDK 21 连接池化 {@link HttpClient} 按超时组合复用 {@link RestTemplate}，强制禁用自动重定向。
 *
 * <p>认证头由调用方按请求设置，客户端本身不持有凭据；提供 {@link ResilienceRegistry} 时
 * 自动为新建客户端挂载断路器、并发舱壁与超时预算拦截器。实现 {@link AutoCloseable}，
 * 采用 LRU 逐条淘汰最久未使用的超时组合（避免一次清空全部在用客户端），并在淘汰与容器销毁调用
 * {@link #close()} 时释放底层 {@code SelectorManager} 平台线程。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServiceHttpClients implements AutoCloseable {

    static final int MAX_CLIENTS = 32;

    private final RestTemplateBuilder builder;

    private final ResilienceRegistry resilienceRegistry;

    private final Map<String, ManagedClient> clients = new LinkedHashMap<>(MAX_CLIENTS, 0.75f, true);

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
        List<HttpClient> evicted = List.of();
        ManagedClient active;
        synchronized (this) {
            active = clients.get(key);
            if (active == null) {
                if (clients.size() >= MAX_CLIENTS) {
                    evicted = evictEldest();
                }
                active = create(connectTimeoutMillis, readTimeoutMillis);
                clients.put(key, active);
            }
        }
        closeHttpClients(evicted);
        return active.restTemplate();
    }

    private List<HttpClient> evictEldest() {
        Iterator<Map.Entry<String, ManagedClient>> iterator = clients.entrySet().iterator();
        if (!iterator.hasNext()) {
            return List.of();
        }
        Map.Entry<String, ManagedClient> eldest = iterator.next();
        iterator.remove();
        return List.of(eldest.getValue().httpClient());
    }

    /**
     * 关闭全部已缓存的 JDK 21 {@link HttpClient} 实例，释放 {@code SelectorManager} 平台线程与空闲连接池。
     */
    @Override
    public void close() {
        List<HttpClient> toClose;
        synchronized (this) {
            toClose = drainHttpClients();
        }
        closeHttpClients(toClose);
    }

    private List<HttpClient> drainHttpClients() {
        if (clients.isEmpty()) {
            return List.of();
        }
        List<HttpClient> collected = new ArrayList<>(clients.size());
        for (ManagedClient entry : clients.values()) {
            collected.add(entry.httpClient());
        }
        clients.clear();
        return collected;
    }

    private static void closeHttpClients(List<HttpClient> httpClients) {
        for (HttpClient httpClient : httpClients) {
            try {
                httpClient.close();
            } catch (RuntimeException ignored) {
                // 单个客户端关闭异常不影响其余客户端释放底层线程
            }
        }
    }

    private ManagedClient create(int connectTimeoutMillis, int readTimeoutMillis) {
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
        return new ManagedClient(configured.build(), jdkHttpClient);
    }

    private record ManagedClient(RestTemplate restTemplate, HttpClient httpClient) {
    }
}
