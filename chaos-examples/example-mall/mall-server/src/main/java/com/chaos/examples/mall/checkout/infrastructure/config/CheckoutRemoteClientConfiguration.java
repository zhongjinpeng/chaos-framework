package com.chaos.examples.mall.checkout.infrastructure.config;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.infrastructure.client.adapter.RestClientOrderRemoteAdapter;
import com.chaos.examples.order.api.client.OrderHttpApi;
import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.ServiceRestClients;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import feign.RequestInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 结算业务包调用 {@code order-service} 的出站客户端装配配置。
 *
 * <p>商城内只有 checkout 业务包发起跨服务调用（见 {@code checkout.infrastructure.client}），
 * 因此令牌透传与幂等键注入属于 checkout 的基础设施装配，而不是服务级配置。</p>
 *
 * <p>远程订单适配器由 {@code example.order-client.type} 选择：{@code feign}（默认）使用
 * {@code FeignOrderRemoteAdapter}；{@code http-exchange} 使用本类注册的 {@link RestClientOrderRemoteAdapter}，
 * 两者共用订单服务 {@code order-api} 发布的唯一 HTTP 契约，不在商城内重复声明订单接口。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Configuration(proxyBeanMethods = false)
public class CheckoutRemoteClientConfiguration {

    /**
     * 注册跨服务调用入站 Bearer 令牌透传提供者，调用 {@code order-service} 时保留当前用户身份。
     *
     * @return 服务间令牌提供者
     */
    @Bean
    @ConditionalOnMissingBean(ServiceTokenProvider.class)
    public ServiceTokenProvider mallServiceTokenProvider() {
        return new RequestBearerTokenProvider();
    }

    /**
     * 将 {@link ServiceTokenProvider} 桥接至 OpenFeign 出站请求拦截器。
     *
     * @param serviceTokenProvider 服务间令牌提供者
     * @return OpenFeign 令牌透传拦截器
     */
    @Bean
    @ConditionalOnMissingBean(ServiceTokenFeignInterceptor.class)
    public ServiceTokenFeignInterceptor mallServiceTokenFeignInterceptor(ServiceTokenProvider serviceTokenProvider) {
        return new ServiceTokenFeignInterceptor(serviceTokenProvider);
    }

    /**
     * 为跨服务写请求自动派生或生成 {@code Idempotency-Key} 请求头，满足下游 {@code order-service} 幂等契约。
     *
     * @return OpenFeign 幂等键注入拦截器
     */
    @Bean
    public RequestInterceptor mallIdempotencyFeignInterceptor() {
        return template -> {
            String method = template.method();
            if (method == null || "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)) {
                return;
            }
            if (template.headers().containsKey(ChaosHeaders.IDEMPOTENCY_KEY)) {
                return;
            }
            template.header(ChaosHeaders.IDEMPOTENCY_KEY, outboundIdempotencyKey());
        };
    }

    /**
     * {@code example.order-client.type=http-exchange} 时，基于订单服务公开契约 {@link OrderHttpApi}
     * 生成声明式代理并注册 RestClient 远程订单适配器。底层 {@link RestClient} 由 {@code ServiceRestClients} 创建
     * （Trace / 令牌透传、弹性治理与 {@code Result} 拆包），再追加与 OpenFeign 一致的幂等键注入。
     *
     * <p>目标地址读取 {@code example.order-client.base-url}（默认 {@code http://localhost:8081}），
     * 使用 {@link Environment} 读取而不是 {@code @Value} 占位符，便于示例代码被原样复制。</p>
     *
     * @param serviceRestClients 框架受治理的 {@code @HttpExchange} 代理工厂
     * @param environment Spring 环境
     * @return RestClient 远程订单适配器
     */
    @Bean
    @ConditionalOnProperty(name = "example.order-client.type", havingValue = "http-exchange")
    public OrderRemotePort restClientOrderRemoteAdapter(ServiceRestClients serviceRestClients, Environment environment) {
        String baseUrl = environment.getProperty("example.order-client.base-url", "http://localhost:8081");
        RestClient restClient = serviceRestClients.createRestClient(baseUrl, 1500, 3000).mutate()
                .requestInterceptor((request, body, execution) -> {
                    HttpMethod method = request.getMethod();
                    if (!HttpMethod.GET.equals(method) && !HttpMethod.HEAD.equals(method)
                            && !request.getHeaders().containsHeader(ChaosHeaders.IDEMPOTENCY_KEY)) {
                        request.getHeaders().set(ChaosHeaders.IDEMPOTENCY_KEY, outboundIdempotencyKey());
                    }
                    return execution.execute(request, body);
                })
                .build();
        OrderHttpApi orderHttpApi = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient))
                .build()
                .createClient(OrderHttpApi.class);
        return new RestClientOrderRemoteAdapter(orderHttpApi);
    }

    /**
     * 派生出站写请求的幂等键：优先沿用入站请求的 {@code Idempotency-Key}（加 {@code mall-} 前缀，
     * 客户端重试时下游得到同一个键），没有入站键时生成随机键。
     *
     * @return 出站幂等键
     */
    static String outboundIdempotencyKey() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servletAttributes) {
            HttpServletRequest inbound = servletAttributes.getRequest();
            String inboundKey = inbound.getHeader(ChaosHeaders.IDEMPOTENCY_KEY);
            if (inboundKey != null && !inboundKey.isBlank()) {
                return "mall-" + inboundKey.trim();
            }
        }
        return "mall-" + UUID.randomUUID();
    }
}
