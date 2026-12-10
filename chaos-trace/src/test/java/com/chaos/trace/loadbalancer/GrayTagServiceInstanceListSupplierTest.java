package com.chaos.trace.loadbalancer;

import org.springframework.util.LinkedMultiValueMap;
import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultRequest;
import org.springframework.cloud.client.loadbalancer.RequestData;
import org.springframework.cloud.client.loadbalancer.RequestDataContext;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import reactor.core.publisher.Flux;

/**
 * {@link GrayTagServiceInstanceListSupplier} 灰度路由选实例与基线回退测试。
 */
class GrayTagServiceInstanceListSupplierTest {

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void shouldRouteToMatchingGrayInstancesAndFallbackToBaseline() {
        ServiceInstance baseline = new DefaultServiceInstance("i-1", "order-service", "10.0.0.1", 8080, false, Map.of());
        ServiceInstance grayV2 = new DefaultServiceInstance(
                "i-2", "order-service", "10.0.0.2", 8080, false, Map.of("chaos.gray", "v2"));
        ServiceInstanceListSupplier delegate = fixedSupplier("order-service", List.of(baseline, grayV2));
        GrayTagServiceInstanceListSupplier supplier = new GrayTagServiceInstanceListSupplier(delegate, "chaos.gray");

        // 1. 无灰度标请求只走基线实例，避免误入灰度
        assertThat(supplier.get().blockFirst()).containsExactly(baseline);

        // 2. 请求头带匹配灰度标 v2 时路由至灰度实例
        HttpHeaders v2Headers = new HttpHeaders();
        v2Headers.add(ChaosHeaders.GRAY_TAG, "v2");
        DefaultRequest<RequestDataContext> v2Request = requestWithHeaders(v2Headers);
        assertThat(supplier.get(v2Request).blockFirst()).containsExactly(grayV2);

        // 3. 请求头带未知灰度标 v3（目标服务未建该灰度环境）时平滑回退基线实例
        HttpHeaders v3Headers = new HttpHeaders();
        v3Headers.add(ChaosHeaders.GRAY_TAG, "v3");
        assertThat(supplier.get(requestWithHeaders(v3Headers)).blockFirst()).containsExactly(baseline);

        // 4. 请求头未传但线程上下文 RequestContext 持有灰度标时正常生效
        RequestContext.setGrayTag("v2");
        assertThat(supplier.get().blockFirst()).containsExactly(grayV2);
    }

    @Test
    void shouldFallbackToAllInstancesWhenNoBaselineExists() {
        ServiceInstance grayOnly = new DefaultServiceInstance(
                "i-2", "order-service", "10.0.0.2", 8080, false, Map.of("chaos.gray", "v2"));
        GrayTagServiceInstanceListSupplier supplier = new GrayTagServiceInstanceListSupplier(
                fixedSupplier("order-service", List.of(grayOnly)));

        assertThat(supplier.get().blockFirst()).containsExactly(grayOnly);
        assertThat(supplier.selectInstances(List.of(), "v2")).isEmpty();
    }

    private static DefaultRequest<RequestDataContext> requestWithHeaders(HttpHeaders headers) {
        RequestData requestData = new RequestData(
                HttpMethod.GET, URI.create("http://order-service/api/orders"), headers, new LinkedMultiValueMap<>(), Map.of());
        return new DefaultRequest<>(new RequestDataContext(requestData));
    }

    private static ServiceInstanceListSupplier fixedSupplier(String serviceId, List<ServiceInstance> instances) {
        return new ServiceInstanceListSupplier() {
            @Override
            public String getServiceId() {
                return serviceId;
            }

            @Override
            public Flux<List<ServiceInstance>> get() {
                return Flux.just(instances);
            }
        };
    }
}
