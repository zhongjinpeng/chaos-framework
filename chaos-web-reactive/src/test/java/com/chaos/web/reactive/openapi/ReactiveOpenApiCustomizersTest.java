package com.chaos.web.reactive.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.dict.Dict;
import com.chaos.core.result.ApiResult;
import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import com.chaos.web.reactive.annotation.IgnoreReactiveWrap;
import com.chaos.web.reactive.idempotent.Idempotent;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.method.HandlerMethod;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * WebFlux 响应式栈 OpenAPI 操作与属性定制器单元测试。
 */
class ReactiveOpenApiCustomizersTest {

    private final ReactiveResultOperationCustomizer customizer = new ReactiveResultOperationCustomizer();

    @Test
    void shouldUnwrapMonoFluxAndResponseEntityIntoApiResultAndDocumentIdempotencyHeader() throws Exception {
        StringSchema orderSchema = new StringSchema();
        Operation monoOp = operation("application/json", "200", orderSchema);
        customizer.customize(monoOp, handler("createOrder"));
        customizer.customize(monoOp, handler("createOrder"));

        Schema<?> wrappedMono = monoOp.getResponses().get("200").getContent().get("application/json").getSchema();
        assertThat(wrappedMono.getProperties()).containsKeys("code", "message", "data", "traceId", "timestamp");
        assertThat(wrappedMono.getProperties().get("data")).isSameAs(orderSchema);
        assertThat(monoOp.getParameters()).singleElement().satisfies(param -> {
            assertThat(param.getName()).isEqualTo(ChaosHeaders.IDEMPOTENCY_KEY);
            assertThat(param.getIn()).isEqualTo("header");
            assertThat(param.getRequired()).isTrue();
        });

        // Flux<T>（无论上游传入元素 Schema 还是 ArraySchema 均包装为 ApiResult<List<T>>，不双层嵌套）
        StringSchema itemSchema = new StringSchema();
        Operation fluxOp = operation("application/json", "200", itemSchema);
        customizer.customize(fluxOp, handler("listOrders"));
        Schema<?> wrappedFlux = fluxOp.getResponses().get("200").getContent().get("application/json").getSchema();
        assertThat(wrappedFlux.getProperties().get("data")).isInstanceOf(ArraySchema.class);
        assertThat(((ArraySchema) wrappedFlux.getProperties().get("data")).getItems()).isSameAs(itemSchema);

        ArraySchema preArray = new ArraySchema().items(itemSchema);
        Operation fluxArrayOp = operation("application/json", "200", preArray);
        customizer.customize(fluxArrayOp, handler("listOrders"));
        Schema<?> wrappedPreArray = fluxArrayOp.getResponses().get("200")
                .getContent().get("application/json").getSchema();
        assertThat(wrappedPreArray.getProperties().get("data")).isSameAs(preArray);

        // Mono<ResponseEntity<T>>
        StringSchema entityPayload = new StringSchema();
        Operation entityOp = operation("application/json", "200", entityPayload);
        customizer.customize(entityOp, handler("responseEntityOrder"));
        Schema<?> wrappedEntity = entityOp.getResponses().get("200").getContent().get("application/json").getSchema();
        assertThat(wrappedEntity.getProperties().get("data")).isSameAs(entityPayload);
    }

    @Test
    void shouldSkipIgnoredExplicitApiResultBinaryStreamingAndWhenResponseWrapDisabled() throws Exception {
        for (String method : new String[]{"ignored", "explicitApiResult", "binaryBytes", "sseStream"}) {
            StringSchema original = new StringSchema();
            Operation op = operation("application/json", "200", original);
            customizer.customize(op, handler(method));
            assertThat(op.getResponses().get("200").getContent().get("application/json").getSchema())
                    .as("method %s should not be wrapped", method)
                    .isSameAs(original);
        }

        ReactiveResultOperationCustomizer disabledWrap =
                new ReactiveResultOperationCustomizer(false, "X-Custom-Idem");
        StringSchema original = new StringSchema();
        Operation op = operation("application/json", "200", original);
        disabledWrap.customize(op, handler("createOrder"));
        assertThat(op.getResponses().get("200").getContent().get("application/json").getSchema()).isSameAs(original);
        assertThat(op.getParameters()).singleElement()
                .satisfies(param -> assertThat(param.getName()).isEqualTo("X-Custom-Idem"));
    }

    @Test
    void shouldEnhanceSensitiveAndDictSchemaProperties() throws Exception {
        ReactiveSchemaPropertyCustomizer propCustomizer = new ReactiveSchemaPropertyCustomizer();
        ObjectSchema parent = new ObjectSchema();

        var emailField = ReactiveView.class.getDeclaredField("email");
        StringSchema emailSchema = new StringSchema();
        propCustomizer.customize(emailSchema, new AnnotatedType()
                .propertyName("email")
                .parent(parent)
                .ctxAnnotations(emailField.getAnnotations()));
        assertThat(emailSchema.getExtensions())
                .containsEntry(ReactiveSchemaPropertyCustomizer.EXT_SENSITIVE, "EMAIL");
        assertThat(emailSchema.getDescription()).contains("EMAIL");

        var stateField = ReactiveView.class.getDeclaredField("state");
        StringSchema stateSchema = new StringSchema();
        propCustomizer.customize(stateSchema, new AnnotatedType()
                .propertyName("state")
                .parent(parent)
                .ctxAnnotations(stateField.getAnnotations()));
        assertThat(stateSchema.getExtensions())
                .containsEntry(ReactiveSchemaPropertyCustomizer.EXT_DICT, "order_state");
        assertThat(parent.getProperties()).containsKey("stateLabel");
    }

    private static Operation operation(String media, String status, Schema<?> schema) {
        return new Operation().responses(new ApiResponses().addApiResponse(
                status,
                new ApiResponse().content(new Content().addMediaType(media, new MediaType().schema(schema)))));
    }

    private HandlerMethod handler(String name) throws Exception {
        return new HandlerMethod(this, getClass().getDeclaredMethod(name));
    }

    @Idempotent
    Mono<OrderPayload> createOrder() {
        return Mono.empty();
    }

    Flux<OrderPayload> listOrders() {
        return Flux.empty();
    }

    Mono<ResponseEntity<OrderPayload>> responseEntityOrder() {
        return Mono.empty();
    }

    @IgnoreReactiveWrap
    Mono<OrderPayload> ignored() {
        return Mono.empty();
    }

    Mono<ResponseEntity<ApiResult<OrderPayload>>> explicitApiResult() {
        return Mono.empty();
    }

    Mono<ResponseEntity<byte[]>> binaryBytes() {
        return Mono.empty();
    }

    @GetMapping(produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<OrderPayload> sseStream() {
        return Flux.empty();
    }

    record OrderPayload(String orderNo) {
    }

    static final class ReactiveView {
        @Sensitive(SensitiveStrategy.EMAIL)
        String email;

        @Dict("order_state")
        String state;
    }
}
