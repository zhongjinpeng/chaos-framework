package com.chaos.trace.loadbalancer;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.Request;
import org.springframework.cloud.client.loadbalancer.RequestData;
import org.springframework.cloud.client.loadbalancer.RequestDataContext;
import org.springframework.cloud.loadbalancer.core.DelegatingServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.http.HttpHeaders;
import reactor.core.publisher.Flux;

/**
 * 基于灰度流量标签（{@code X-Gray-Tag}）过滤服务实例的负载均衡装饰器。
 *
 * <p>选路策略：</p>
 * <ul>
 *     <li>请求携带灰度标签时，优先选择元数据 {@code grayMetadataKey} 等于该标签的灰度实例；若目标服务未部署对应灰度实例，
 *     平滑回退至无灰度元数据的基线实例（无基线实例时回退全部实例），避免整条调用链要求全服务同步建灰度环境；</li>
 *     <li>普通非灰度流量优先选择无灰度元数据的基线实例，防止常规流量误入灰度金丝雀节点。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class GrayTagServiceInstanceListSupplier extends DelegatingServiceInstanceListSupplier {

    /**
     * 默认实例灰度元数据键（与 {@code NacosConventions#grayMetadataKey()} 默认值保持一致）。
     */
    public static final String DEFAULT_GRAY_METADATA_KEY = "chaos.gray";

    private final String grayMetadataKey;

    /**
     * 使用默认元数据键 {@code chaos.gray} 创建装饰器。
     *
     * @param delegate 下游实例列表提供者
     */
    public GrayTagServiceInstanceListSupplier(ServiceInstanceListSupplier delegate) {
        this(delegate, DEFAULT_GRAY_METADATA_KEY);
    }

    /**
     * 使用指定实例元数据键创建装饰器。
     *
     * @param delegate 下游实例列表提供者
     * @param grayMetadataKey 实例元数据中标识灰度版本的键名
     */
    public GrayTagServiceInstanceListSupplier(ServiceInstanceListSupplier delegate, String grayMetadataKey) {
        super(Objects.requireNonNull(delegate, "delegate must not be null"));
        this.grayMetadataKey = (grayMetadataKey == null || grayMetadataKey.isBlank())
                ? DEFAULT_GRAY_METADATA_KEY
                : grayMetadataKey.trim();
    }

    @Override
    public Flux<List<ServiceInstance>> get() {
        String grayTag = RequestContext.grayTag();
        return getDelegate().get().map(instances -> selectInstances(instances, grayTag));
    }

    @Override
    public Flux<List<ServiceInstance>> get(Request request) {
        String grayTag = resolveGrayTag(request);
        return getDelegate().get(request).map(instances -> selectInstances(instances, grayTag));
    }

    /**
     * 按灰度标签从候选实例中筛选目标实例集合。
     *
     * @param instances 原始候选实例列表
     * @param grayTag 当前请求的灰度标签，为空表示基线流量
     * @return 筛选后的实例列表
     */
    public List<ServiceInstance> selectInstances(List<ServiceInstance> instances, String grayTag) {
        if (instances == null || instances.isEmpty()) {
            return List.of();
        }
        String normalizedTag = grayTag == null ? "" : grayTag.trim();
        if (!normalizedTag.isEmpty()) {
            List<ServiceInstance> matched = instances.stream()
                    .filter(instance -> normalizedTag.equals(metadataGrayTag(instance)))
                    .toList();
            if (!matched.isEmpty()) {
                return matched;
            }
        }
        List<ServiceInstance> baseline = instances.stream()
                .filter(instance -> metadataGrayTag(instance).isEmpty())
                .toList();
        return baseline.isEmpty() ? instances : baseline;
    }

    private String resolveGrayTag(Request<?> request) {
        if (request != null && request.getContext() instanceof RequestDataContext dataContext) {
            RequestData clientRequest = dataContext.getClientRequest();
            if (clientRequest != null) {
                HttpHeaders headers = clientRequest.getHeaders();
                if (headers != null) {
                    String headerValue = headers.getFirst(ChaosHeaders.GRAY_TAG);
                    if (headerValue != null && !headerValue.isBlank()) {
                        return headerValue.trim();
                    }
                }
            }
        }
        return RequestContext.grayTag();
    }

    private String metadataGrayTag(ServiceInstance instance) {
        if (instance == null) {
            return "";
        }
        Map<String, String> metadata = instance.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return "";
        }
        String value = metadata.get(grayMetadataKey);
        return value == null ? "" : value.trim();
    }
}
