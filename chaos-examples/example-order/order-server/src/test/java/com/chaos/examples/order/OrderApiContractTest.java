package com.chaos.examples.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.exception.ChaosException;
import com.chaos.core.result.ApiResult;
import com.chaos.core.result.PageResult;
import com.chaos.examples.order.api.client.OrderApiClient;
import com.chaos.examples.order.api.client.OrderHttpApi;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import com.chaos.examples.order.application.result.OrderResult;
import com.chaos.examples.order.domain.model.order.OrderStatus;
import com.chaos.examples.order.interfaces.rest.OrderController;
import com.chaos.examples.order.interfaces.rest.response.OrderResponse;
import com.chaos.http.client.feign.ChaosFeignResultDecoder;
import com.chaos.web.result.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import feign.Request;
import feign.Response;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.TreeMap;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * 验证 example-order-service REST 响应与 example-order-api OpenFeign 契约兼容。
 */
class OrderApiContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private final ChaosFeignResultDecoder decoder = new ChaosFeignResultDecoder(
            (response, type) -> null,
            objectMapper,
            (code, message) -> new ChaosException(
                    com.chaos.core.exception.CommonErrorCode.BAD_REQUEST, message));

    @Test
    void feignContractShouldDecodeOrderResponseEnvelope() throws Exception {
        OrderResponse serverResponse = OrderResponse.from(new OrderResult(
                10L, "ORD-001", "tenant-a", "buyer-1", new BigDecimal("88.50"),
                OrderStatus.CREATED.code(), LocalDateTime.of(2026, 5, 25, 10, 0)));
        String json = objectMapper.writeValueAsString(Result.success(serverResponse));

        Method createMethod = OrderApiClient.class.getMethod("createOrder", CreateOrderApiRequest.class);
        Object decoded = decoder.decode(httpResponse(json), createMethod.getGenericReturnType());

        assertThat(decoded).isInstanceOfSatisfying(OrderDTO.class, dto -> {
            assertThat(dto.id()).isEqualTo(10L);
            assertThat(dto.orderNo()).isEqualTo("ORD-001");
            assertThat(dto.status()).isEqualTo("CREATED");
            assertThat(dto.amount()).isEqualByComparingTo("88.50");
        });
    }

    @Test
    void feignContractShouldDecodePageOrderResponseEnvelope() throws Exception {
        OrderResponse serverResponse = OrderResponse.from(new OrderResult(
                11L, "ORD-002", "tenant-a", "buyer-2", new BigDecimal("19.90"),
                OrderStatus.PAID.code(), LocalDateTime.of(2026, 5, 25, 11, 0)));
        PageResult<OrderResponse> page = new PageResult<>(List.of(serverResponse), 1, 1, 10);
        String json = objectMapper.writeValueAsString(Result.success(page));

        Method pageMethod = OrderApiClient.class.getMethod("pageOrders", long.class, long.class);
        Object decoded = decoder.decode(httpResponse(json), pageMethod.getGenericReturnType());

        assertThat(decoded).isInstanceOf(PageResult.class);
        PageResult<?> result = (PageResult<?>) decoded;
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.records()).singleElement().isInstanceOfSatisfying(OrderDTO.class, dto ->
                assertThat(dto.orderNo()).isEqualTo("ORD-002"));
    }

    /**
     * 契约接口的 HTTP 方法不能是 default 方法：Feign 会直接执行 default 方法体而不发起远程调用。
     */
    @Test
    void feignContractMethodsShouldAllBeRemoteCalls() {
        List<String> localDefaults = Arrays.stream(OrderApiClient.class.getDeclaredMethods())
                .filter(Method::isDefault)
                .map(Method::getName)
                .toList();

        assertThat(localDefaults).as("OrderApiClient 中不会发起 HTTP 调用的 default 方法").isEmpty();
    }

    /**
     * 服务端领域状态编码与契约发布的状态常量必须一一对应，防止消费方按错误拼写判断状态。
     */
    @Test
    void publishedStatusConstantsShouldMatchServerOrderStatus() throws IllegalAccessException {
        Set<String> published = new java.util.HashSet<>();
        for (Field field : OrderDTO.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getName().startsWith("STATUS_")) {
                published.add((String) field.get(null));
            }
        }
        Set<String> serverStatuses = Arrays.stream(OrderStatus.values()).map(OrderStatus::code).collect(Collectors.toSet());

        assertThat(published).isEqualTo(serverStatuses);
    }

    /**
     * order-api 中的 OpenFeign 契约与 {@code @HttpExchange} 契约必须逐方法声明相同的 HTTP 方法、路径、参数与报文结构，
     * 否则两种调用方式会在运行期出现 404 / 400 或字段丢失。
     */
    @Test
    void feignAndHttpExchangeContractsShouldDeclareIdenticalEndpoints() {
        Map<String, String> feign = feignEndpoints();
        Map<String, String> httpExchange = httpExchangeEndpoints();

        assertThat(feign).isNotEmpty();
        assertThat(httpExchange).as("OrderHttpApi 与 OrderApiClient 声明的接口").isEqualTo(feign);
    }

    /**
     * 契约中声明的每个接口都必须由 {@link OrderController} 以相同的 HTTP 方法、路径、查询参数与报文字段提供。
     */
    @Test
    void orderControllerShouldServeEveryDeclaredContractEndpoint() {
        Map<String, String> served = new TreeMap<>();
        String basePath = classPath(AnnotatedElementUtils.findMergedAnnotation(OrderController.class, RequestMapping.class));
        for (Method method : OrderController.class.getDeclaredMethods()) {
            RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
            if (mapping == null || !Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            served.put(
                    mapping.method()[0].name() + " " + join(basePath, first(mapping.path(), mapping.value())),
                    describe(method));
        }

        assertThat(served).containsAllEntriesOf(feignEndpoints());
    }

    private static Map<String, String> feignEndpoints() {
        FeignClient client = AnnotatedElementUtils.findMergedAnnotation(OrderApiClient.class, FeignClient.class);
        assertThat(client).isNotNull();
        Map<String, String> endpoints = new TreeMap<>();
        for (Method method : OrderApiClient.class.getDeclaredMethods()) {
            RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
            assertThat(mapping).as("Feign 方法 %s 缺少映射注解", method.getName()).isNotNull();
            endpoints.put(
                    mapping.method()[0].name() + " " + join(client.path(), first(mapping.path(), mapping.value())),
                    describe(method));
        }
        return endpoints;
    }

    private static Map<String, String> httpExchangeEndpoints() {
        HttpExchange type = AnnotatedElementUtils.findMergedAnnotation(OrderHttpApi.class, HttpExchange.class);
        assertThat(type).isNotNull();
        Map<String, String> endpoints = new TreeMap<>();
        for (Method method : OrderHttpApi.class.getDeclaredMethods()) {
            HttpExchange exchange = AnnotatedElementUtils.findMergedAnnotation(method, HttpExchange.class);
            assertThat(exchange).as("HttpExchange 方法 %s 缺少映射注解", method.getName()).isNotNull();
            endpoints.put(exchange.method() + " " + join(type.value(), exchange.value()), describe(method));
        }
        return endpoints;
    }

    /**
     * 描述一个接口的参数与报文结构：查询参数名与默认值、请求体与响应体（含分页元素）的 record 字段名。
     */
    private static String describe(Method method) {
        List<String> parts = new ArrayList<>();
        for (Parameter parameter : method.getParameters()) {
            RequestParam param = AnnotatedElementUtils.findMergedAnnotation(parameter, RequestParam.class);
            if (param != null) {
                String name = param.name().isEmpty() ? parameter.getName() : param.name();
                String defaultValue = ValueConstants.DEFAULT_NONE.equals(param.defaultValue()) ? "" : "=" + param.defaultValue();
                parts.add("query:" + name + defaultValue);
            } else if (parameter.isAnnotationPresent(RequestBody.class)) {
                parts.add("body:" + shape(parameter.getParameterizedType()));
            }
        }
        parts.add("returns:" + shape(method.getGenericReturnType()));
        return String.join(", ", parts);
    }

    private static String shape(Type type) {
        if (type instanceof ParameterizedType parameterized && parameterized.getRawType() == PageResult.class) {
            return "page<" + shape(parameterized.getActualTypeArguments()[0]) + ">";
        }
        if (type instanceof Class<?> clazz && clazz.isRecord()) {
            return Arrays.stream(clazz.getRecordComponents()).map(RecordComponent::getName).toList().toString();
        }
        return type.getTypeName();
    }

    private static String classPath(RequestMapping mapping) {
        return mapping == null ? "" : first(mapping.path(), mapping.value());
    }

    private static String first(String[] primary, String[] fallback) {
        String[] values = primary.length > 0 ? primary : fallback;
        return values.length == 0 ? "" : values[0];
    }

    private static String join(String base, String path) {
        String normalizedBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return normalizedBase + (path.startsWith("/") || path.isEmpty() ? path : "/" + path);
    }

    private static Response httpResponse(String body) {
        Request request = Request.create(
                Request.HttpMethod.GET, "http://example-order-service/api/orders",
                Map.of(), null, StandardCharsets.UTF_8, null);
        return Response.builder()
                .status(200)
                .request(request)
                .headers(Map.of("Content-Type", List.of("application/json")))
                .body(body, StandardCharsets.UTF_8)
                .build();
    }
}
