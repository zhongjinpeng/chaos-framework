package com.chaos.http.client;

import com.chaos.core.resilience.ResilienceRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;

/**
 * HTTP 客户端工厂：基于 JDK 21 连接池化 {@link HttpClient} 按超时组合复用 {@link RestTemplate}，强制禁用自动重定向。
 *
 * <p>认证头由调用方按请求设置，客户端本身不持有凭据；提供 {@link ResilienceRegistry} 时
 * 自动为新建客户端挂载断路器、并发舱壁与超时预算拦截器。实现 {@link AutoCloseable}，
 * 缓存按 LRU 逐条淘汰最久未使用的超时组合。</p>
 *
 * <p>使用默认错误处理器时替换为有界版本：4xx/5xx 响应体最多读取 {@value #MAX_ERROR_BODY_BYTES} 字节后再构造
 * {@code HttpStatusCodeException}，避免下游返回超大错误体时整体读入内存。</p>
 *
 * <p>生命周期归属：本工厂是全部底层 JDK {@link HttpClient} 的唯一所有者，调用方（如
 * {@link ClientCredentialsTokenProvider}、{@link ServiceRestClients}）可长期持有返回的 {@link RestTemplate}。
 * 因此淘汰只把客户端移出缓存、<b>不会</b>关闭它：仍被调用方引用的客户端继续可用，不再被引用的客户端
 * 由 JDK 在垃圾回收后自动停止其 {@code SelectorManager} 线程；容器销毁调用 {@link #close()} 时统一关闭
 * 缓存中及已淘汰但仍存活的全部客户端。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServiceHttpClients implements AutoCloseable {

    static final int MAX_CLIENTS = 32;

    static final int MAX_ERROR_BODY_BYTES = 64 * 1024;

    private final RestTemplateBuilder builder;

    private final ResilienceRegistry resilienceRegistry;

    private final Map<String, ManagedClient> clients = new LinkedHashMap<>(MAX_CLIENTS, 0.75f, true);

    /**
     * 已淘汰但可能仍被调用方持有的客户端；弱引用不阻止回收，仅用于容器销毁时统一关闭。
     */
    private final List<WeakReference<HttpClient>> retired = new ArrayList<>();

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
        synchronized (this) {
            ManagedClient active = clients.get(key);
            if (active == null) {
                if (clients.size() >= MAX_CLIENTS) {
                    evictEldest();
                }
                active = create(connectTimeoutMillis, readTimeoutMillis);
                clients.put(key, active);
            }
            return active.restTemplate();
        }
    }

    private void evictEldest() {
        Iterator<Map.Entry<String, ManagedClient>> iterator = clients.entrySet().iterator();
        if (!iterator.hasNext()) {
            return;
        }
        Map.Entry<String, ManagedClient> eldest = iterator.next();
        iterator.remove();
        // 调用方可能仍持有该客户端，不能在此关闭；只记录弱引用以便销毁时统一释放
        retired.removeIf(reference -> reference.get() == null);
        retired.add(new WeakReference<>(eldest.getValue().httpClient()));
    }

    /**
     * 关闭全部已缓存及已淘汰但仍存活的 JDK 21 {@link HttpClient} 实例，释放 {@code SelectorManager}
     * 平台线程与空闲连接池；之后由本工厂创建的客户端均不可再使用。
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
        List<HttpClient> collected = new ArrayList<>(clients.size() + retired.size());
        for (ManagedClient entry : clients.values()) {
            collected.add(entry.httpClient());
        }
        for (WeakReference<HttpClient> reference : retired) {
            HttpClient httpClient = reference.get();
            if (httpClient != null) {
                collected.add(httpClient);
            }
        }
        clients.clear();
        retired.clear();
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
        RestTemplate restTemplate = configured.build();
        if (restTemplate.getErrorHandler().getClass() == DefaultResponseErrorHandler.class) {
            restTemplate.setErrorHandler(new BoundedResponseErrorHandler());
        }
        return new ManagedClient(restTemplate, jdkHttpClient);
    }

    /**
     * 只读取有限字节错误响应体的默认错误处理器；超出部分丢弃，状态码与异常类型保持不变。
     */
    static final class BoundedResponseErrorHandler extends DefaultResponseErrorHandler {

        @Override
        protected byte[] getResponseBody(ClientHttpResponse response) {
            try (InputStream body = response.getBody()) {
                return body == null ? new byte[0] : body.readNBytes(MAX_ERROR_BODY_BYTES);
            } catch (IOException ex) {
                return new byte[0];
            }
        }
    }

    private record ManagedClient(RestTemplate restTemplate, HttpClient httpClient) {
    }
}
