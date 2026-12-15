package com.chaos.http.client;

import com.chaos.core.resilience.ResilienceRegistry;
import java.lang.ref.WeakReference;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * HTTP 客户端工厂：基于 JDK 21 连接池化 {@link HttpClient} 按超时组合复用 {@link RestClient}，强制禁用自动重定向。
 *
 * <p>认证头由调用方按请求设置，客户端本身不持有凭据；提供 {@link ResilienceRegistry} 时
 * 自动为新建客户端挂载断路器、并发舱壁与超时预算拦截器。实现 {@link AutoCloseable}，
 * 缓存按 LRU 逐条淘汰最久未使用的超时组合。</p>
 *
 * <p>返回的客户端在调用方 builder 已有的状态处理器之后追加有界错误处理：4xx/5xx 响应体最多读取
 * {@value BoundedErrorResponses#MAX_ERROR_BODY_BYTES} 字节后再构造 {@code HttpStatusCodeException}，避免下游返回
 * 超大错误体时整体读入内存。业务通过 {@code RestClientCustomizer} 注册的状态处理器排在前面，优先生效。</p>
 *
 * <p>生命周期归属：本工厂是全部底层 JDK {@link HttpClient} 的唯一所有者，调用方（如
 * {@link ClientCredentialsTokenProvider}、{@link ServiceRestClients}）可长期持有返回的 {@link RestClient}。
 * 因此淘汰只把客户端移出缓存、<b>不会</b>关闭它：仍被调用方引用的客户端继续可用，不再被引用的客户端
 * 由 JDK 在垃圾回收后自动停止其 {@code SelectorManager} 线程；容器销毁调用 {@link #close()} 时统一关闭
 * 缓存中及已淘汰但仍存活的全部客户端。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServiceHttpClients implements AutoCloseable {

    static final int MAX_CLIENTS = 32;

    private final RestClient.Builder builder;

    private final ResilienceRegistry resilienceRegistry;

    /**
     * 仅测试使用：保留构建器上已有的请求工厂（如 {@code MockRestServiceServer}），不创建 JDK {@link HttpClient}。
     */
    private final boolean useBuilderRequestFactory;

    private final Map<String, ManagedClient> clients = new LinkedHashMap<>(MAX_CLIENTS, 0.75f, true);

    /**
     * 已淘汰但可能仍被调用方持有的客户端；弱引用不阻止回收，仅用于容器销毁时统一关闭。
     */
    private final List<WeakReference<HttpClient>> retired = new ArrayList<>();

    /**
     * 注入 Spring Boot 的客户端构建器。
     *
     * @param builder 已应用 {@code RestClientCustomizer} 的构建器；本工厂只复制使用，不修改它
     */
    public ServiceHttpClients(RestClient.Builder builder) {
        this(builder, null);
    }

    /**
     * 注入构建器与可选的弹性策略注册中心。
     *
     * @param builder 已应用 {@code RestClientCustomizer} 的构建器；本工厂只复制使用，不修改它
     * @param resilienceRegistry 可选断路器与舱壁注册中心
     */
    public ServiceHttpClients(RestClient.Builder builder, ResilienceRegistry resilienceRegistry) {
        this(builder, resilienceRegistry, false);
    }

    private ServiceHttpClients(
            RestClient.Builder builder, ResilienceRegistry resilienceRegistry, boolean useBuilderRequestFactory) {
        this.builder = Objects.requireNonNull(builder, "builder must not be null").clone();
        this.resilienceRegistry = resilienceRegistry;
        this.useBuilderRequestFactory = useBuilderRequestFactory;
    }

    /**
     * 测试入口：沿用构建器上已绑定的请求工厂（例如 {@code MockRestServiceServer.bindTo(builder)}），
     * 其余错误处理与拦截器装配与生产一致。
     */
    static ServiceHttpClients usingBuilderRequestFactory(RestClient.Builder builder) {
        return new ServiceHttpClients(builder, null, true);
    }

    /**
     * 测试入口：返回指定超时组合当前缓存客户端底层的 JDK {@link HttpClient}。
     */
    HttpClient jdkHttpClient(int connectTimeoutMillis, int readTimeoutMillis) {
        return managed(connectTimeoutMillis, readTimeoutMillis).httpClient();
    }

    /**
     * 读取或创建指定超时组合的客户端。
     *
     * @param connectTimeoutMillis 连接超时毫秒数，必须为正数
     * @param readTimeoutMillis 读取超时毫秒数，必须为正数
     * @return 线程安全、连接池复用、禁止重定向且错误体有界的客户端
     */
    public RestClient forTimeouts(int connectTimeoutMillis, int readTimeoutMillis) {
        return managed(connectTimeoutMillis, readTimeoutMillis).restClient();
    }

    /**
     * 返回与 {@link #forTimeouts(int, int)} 共用同一连接池与拦截器、但尚未挂载有界错误处理的构建器副本，
     * 供需要自定义错误翻译的 {@link ServiceRestClients} 继续配置。
     */
    RestClient.Builder builderForTimeouts(int connectTimeoutMillis, int readTimeoutMillis) {
        return managed(connectTimeoutMillis, readTimeoutMillis).prototype().clone();
    }

    private ManagedClient managed(int connectTimeoutMillis, int readTimeoutMillis) {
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
            return active;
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
        if (eldest.getValue().httpClient() != null) {
            retired.add(new WeakReference<>(eldest.getValue().httpClient()));
        }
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
            if (entry.httpClient() != null) {
                collected.add(entry.httpClient());
            }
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
        RestClient.Builder prototype = builder.clone();
        HttpClient jdkHttpClient = null;
        if (!useBuilderRequestFactory) {
            jdkHttpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(connectTimeoutMillis))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdkHttpClient);
            factory.setReadTimeout(Duration.ofMillis(readTimeoutMillis));
            prototype.requestFactory(factory);
        }
        if (resilienceRegistry != null) {
            prototype.requestInterceptor(new ResilientHttpRequestInterceptor(resilienceRegistry));
        }
        RestClient restClient = prototype.clone()
                .defaultStatusHandler(HttpStatusCode::isError, BoundedErrorResponses::throwFor)
                .build();
        return new ManagedClient(prototype, restClient, jdkHttpClient);
    }

    private record ManagedClient(RestClient.Builder prototype, RestClient restClient, HttpClient httpClient) {
    }
}
