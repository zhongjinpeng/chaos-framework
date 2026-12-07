package com.chaos.web.config;

import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import com.fasterxml.jackson.databind.ser.ContextualSerializer;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.util.List;

/**
 * 基于 {@link Sensitive} 注解的统一响应 JSON 自动脱敏序列化组件（兼容普通 POJO 与 Java 21 {@code record}）。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SensitiveJacksonSerializer extends JsonSerializer<String> implements ContextualSerializer {

    private final SensitiveStrategy strategy;

    private final int prefixKeep;

    private final int suffixKeep;

    private final char maskChar;

    /**
     * 创建未绑定具体字段配置的原型序列化器。
     */
    public SensitiveJacksonSerializer() {
        this(SensitiveStrategy.SECRET, 2, 2, '*');
    }

    /**
     * 创建绑定字段注解配置的脱敏序列化器。
     */
    public SensitiveJacksonSerializer(Sensitive annotation) {
        this(annotation.value(), annotation.prefixKeep(), annotation.suffixKeep(), annotation.maskChar());
    }

    public SensitiveJacksonSerializer(
            SensitiveStrategy strategy, int prefixKeep, int suffixKeep, char maskChar) {
        this.strategy = strategy == null ? SensitiveStrategy.SECRET : strategy;
        this.prefixKeep = prefixKeep;
        this.suffixKeep = suffixKeep;
        this.maskChar = maskChar;
    }

    @Override
    public void serialize(String value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        if (value == null) {
            gen.writeNull();
            return;
        }
        gen.writeString(strategy.mask(value, prefixKeep, suffixKeep, maskChar));
    }

    @Override
    public JsonSerializer<?> createContextual(SerializerProvider prov, BeanProperty property)
            throws JsonMappingException {
        if (property == null || property.getType().getRawClass() != String.class) {
            return prov.findValueSerializer(property == null ? String.class : property.getType().getRawClass(), property);
        }
        Sensitive sensitive = findSensitive(property);
        if (sensitive != null) {
            return new SensitiveJacksonSerializer(sensitive);
        }
        return prov.findValueSerializer(property.getType(), property);
    }

    /**
     * 构建自动扫描所有 {@code String} 属性及 {@code record} 组件 {@link Sensitive} 注解的 Jackson 模块。
     *
     * @return Jackson {@link SimpleModule}
     */
    public static SimpleModule module() {
        SimpleModule module = new SimpleModule("ChaosSensitiveMaskingModule");
        module.setSerializerModifier(new BeanSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(
                    com.fasterxml.jackson.databind.SerializationConfig config,
                    com.fasterxml.jackson.databind.BeanDescription beanDesc,
                    List<BeanPropertyWriter> beanProperties) {
                for (BeanPropertyWriter writer : beanProperties) {
                    if (writer.getType().getRawClass() == String.class) {
                        Sensitive sensitive = findSensitive(writer);
                        if (sensitive != null) {
                            @SuppressWarnings("unchecked")
                            JsonSerializer<Object> assigned =
                                    (JsonSerializer<Object>) (JsonSerializer<?>) new SensitiveJacksonSerializer(sensitive);
                            writer.assignSerializer(assigned);
                        }
                    }
                }
                return beanProperties;
            }
        });
        return module;
    }

    private static Sensitive findSensitive(BeanProperty property) {
        Sensitive direct = property.getAnnotation(Sensitive.class);
        if (direct != null) {
            return direct;
        }
        Sensitive contextAnnotation = property.getContextAnnotation(Sensitive.class);
        if (contextAnnotation != null) {
            return contextAnnotation;
        }
        if (property.getMember() != null) {
            Class<?> declaring = property.getMember().getDeclaringClass();
            if (declaring != null && declaring.isRecord() && declaring.getRecordComponents() != null) {
                for (RecordComponent rc : declaring.getRecordComponents()) {
                    if (rc.getName().equals(property.getName())) {
                        return rc.getAnnotation(Sensitive.class);
                    }
                }
            }
        }
        return null;
    }
}
