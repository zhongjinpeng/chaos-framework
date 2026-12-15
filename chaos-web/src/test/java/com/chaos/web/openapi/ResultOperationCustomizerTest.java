package com.chaos.web.openapi;

import com.chaos.web.annotation.IgnoreResponseWrap;
import com.chaos.web.result.Result;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.method.HandlerMethod;
import static org.assertj.core.api.Assertions.assertThat;

class ResultOperationCustomizerTest {
    private final ResultOperationCustomizer customizer = new ResultOperationCustomizer();
    private final StringSchema original = new StringSchema();

    @Test
    void wrapsJsonOnceAndPreservesTheDeclaredPayloadSchema() throws Exception {
        var operation = operation("application/vnd.acme+json", "200");
        var handler = handler("json");
        customizer.customize(operation, handler);
        customizer.customize(operation, handler);
        var schema = operation.getResponses().get("200").getContent().values().iterator().next().getSchema();
        assertThat(schema.getProperties()).containsKeys("code", "message", "data", "traceId", "timestamp");
        assertThat(schema.getProperties().get("data")).isSameAs(original);
        assertThat(original.getDescription()).isNull();
    }

    @Test
    void skipsRawExplicitResultFilesEventsAndErrors() throws Exception {
        for (var name : new String[]{"raw", "result", "file", "text"}) {
            assertUnchanged(name, "application/json", "200");
        }
        assertUnchanged("json", "text/event-stream", "200");
        assertUnchanged("json", "application/octet-stream", "200");
        assertUnchanged("json", "application/problem+json", "400");
    }

    private void assertUnchanged(String method, String media, String status) throws Exception {
        var operation = operation(media, status);
        customizer.customize(operation, handler(method));
        assertThat(operation.getResponses().get(status).getContent().get(media).getSchema()).isSameAs(original);
    }

    private Operation operation(String media, String status) {
        return new Operation().responses(new ApiResponses().addApiResponse(status, new ApiResponse().content(
                new Content().addMediaType(media, new MediaType().schema(original)))));
    }

    private HandlerMethod handler(String name) throws Exception {
        return new HandlerMethod(this, getClass().getDeclaredMethod(name));
    }

    Object json() { return null; }
    @IgnoreResponseWrap Object raw() { return null; }
    ResponseEntity<Result<Object>> result() { return null; }
    ResponseEntity<byte[]> file() { return null; }
    ResponseEntity<String> text() { return null; }

    @Test
    void enhancesSensitiveAndDictPropertiesInSchema() throws Exception {
        var customizer = new ChaosSchemaPropertyCustomizer();
        var parent = new io.swagger.v3.oas.models.media.ObjectSchema();

        var mobileField = DemoSchemaDto.class.getDeclaredField("mobile");
        var mobileSchema = new StringSchema().description("联系手机号");
        customizer.customize(mobileSchema, new io.swagger.v3.core.converter.AnnotatedType()
                .propertyName("mobile")
                .parent(parent)
                .ctxAnnotations(mobileField.getAnnotations()));
        assertThat(mobileSchema.getExtensions())
                .containsEntry(ChaosSchemaPropertyCustomizer.EXT_SENSITIVE, "MOBILE");
        assertThat(mobileSchema.getDescription()).contains("联系手机号").contains("MOBILE");

        var statusField = DemoSchemaDto.class.getDeclaredField("status");
        var statusSchema = new StringSchema();
        customizer.customize(statusSchema, new io.swagger.v3.core.converter.AnnotatedType()
                .propertyName("status")
                .parent(parent)
                .ctxAnnotations(statusField.getAnnotations()));
        assertThat(statusSchema.getExtensions())
                .containsEntry(ChaosSchemaPropertyCustomizer.EXT_DICT, "order_status")
                .containsEntry(ChaosSchemaPropertyCustomizer.EXT_DICT_LABEL_FIELD, "statusLabel");
        assertThat(statusSchema.getDescription()).contains("order_status").contains("statusLabel");
        assertThat(parent.getProperties()).containsKey("statusLabel");
    }

    static final class DemoSchemaDto {
        @com.chaos.core.sensitive.Sensitive(com.chaos.core.sensitive.SensitiveStrategy.MOBILE)
        String mobile;

        @com.chaos.core.dict.Dict("order_status")
        String status;
    }
}
