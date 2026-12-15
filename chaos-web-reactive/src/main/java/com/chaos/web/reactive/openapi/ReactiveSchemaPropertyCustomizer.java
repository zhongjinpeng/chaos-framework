package com.chaos.web.reactive.openapi;

import com.chaos.core.dict.Dict;
import com.chaos.core.sensitive.Sensitive;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.lang.annotation.Annotation;
import org.springdoc.core.customizers.PropertyCustomizer;

/**
 * WebFlux 响应式栈 OpenAPI 属性定制器：为标注 {@link Sensitive} 与 {@link Dict} 的属性补充描述与扩展元数据（{@code x-chaos-*}）。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveSchemaPropertyCustomizer implements PropertyCustomizer {

    public static final String EXT_SENSITIVE = "x-chaos-sensitive";
    public static final String EXT_DICT = "x-chaos-dict";
    public static final String EXT_DICT_LABEL_FIELD = "x-chaos-dict-label-field";

    @Override
    @SuppressWarnings("rawtypes")
    public Schema customize(Schema property, AnnotatedType type) {
        if (property == null || type == null) {
            return property;
        }
        Annotation[] annotations = type.getCtxAnnotations();
        if (annotations == null || annotations.length == 0) {
            return property;
        }
        Sensitive sensitive = findAnnotation(annotations, Sensitive.class);
        if (sensitive != null) {
            String strategyName = sensitive.value().name();
            property.addExtension(EXT_SENSITIVE, strategyName);
            appendDescription(property, "脱敏字段（策略：" + strategyName + "）");
        }
        Dict dict = findAnnotation(annotations, Dict.class);
        if (dict != null && dict.value() != null && !dict.value().isBlank()) {
            String dictType = dict.value().trim();
            property.addExtension(EXT_DICT, dictType);
            String propName = type.getPropertyName();
            if (propName != null && !propName.isBlank()) {
                String labelField = propName + "Label";
                property.addExtension(EXT_DICT_LABEL_FIELD, labelField);
                appendDescription(property, "字典编码（类型：" + dictType + "，响应自动追加 " + labelField + "）");
                Schema<?> parent = type.getParent();
                if (parent != null && (parent.getProperties() == null || !parent.getProperties().containsKey(labelField))) {
                    parent.addProperty(labelField, new StringSchema()
                            .description("字典 " + dictType + " 展示文案")
                            .nullable(true));
                }
            } else {
                appendDescription(property, "字典编码（类型：" + dictType + "）");
            }
        }
        return property;
    }

    private static <A extends Annotation> A findAnnotation(Annotation[] annotations, Class<A> target) {
        for (Annotation annotation : annotations) {
            if (target.isInstance(annotation)) {
                return target.cast(annotation);
            }
        }
        return null;
    }

    private static void appendDescription(Schema<?> schema, String note) {
        String existing = schema.getDescription();
        if (existing == null || existing.isBlank()) {
            schema.setDescription(note);
            return;
        }
        if (!existing.contains(note)) {
            schema.setDescription(existing + "；" + note);
        }
    }
}
