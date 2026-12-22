package com.chaos.web.reactive.jackson;

import com.chaos.core.constant.ChaosJsonAttributes;
import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.ValueSerializerModifier;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.util.List;

/**
 * WebFlux 响应式栈基于 {@link Sensitive} 注解的统一响应 JSON 自动脱敏序列化器（兼容普通 POJO 与 Java 21 {@code record}）。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveSensitiveJacksonSerializer extends ValueSerializer<String> {

    private final SensitiveStrategy strategy;

    private final int prefixKeep;

    private final int suffixKeep;

    private final char maskChar;

    /**
     * 创建未绑定字段注解的默认序列化器原型。
     */
    public ReactiveSensitiveJacksonSerializer() {
        this(SensitiveStrategy.SECRET, 2, 2, '*');
    }

    /**
     * 根据 {@link Sensitive} 注解配置创建脱敏序列化器。
     *
     * @param annotation 字段或记录组件上的脱敏注解
     */
    public ReactiveSensitiveJacksonSerializer(Sensitive annotation) {
        this(annotation.value(), annotation.prefixKeep(), annotation.suffixKeep(), annotation.maskChar());
    }

    /**
     * 根据显式策略参数创建脱敏序列化器。
     */
    public ReactiveSensitiveJacksonSerializer(
            SensitiveStrategy strategy, int prefixKeep, int suffixKeep, char maskChar) {
        this.strategy = strategy == null ? SensitiveStrategy.SECRET : strategy;
        this.prefixKeep = prefixKeep;
        this.suffixKeep = suffixKeep;
        this.maskChar = maskChar;
    }

    @Override
    public void serialize(String value, JsonGenerator gen, SerializationContext serializers) {
        if (value == null) {
            gen.writeNull();
            return;
        }
        if (Boolean.TRUE.equals(serializers.getAttribute(ChaosJsonAttributes.RAW_VALUES))) {
            gen.writeString(value);
            return;
        }
        gen.writeString(strategy.mask(value, prefixKeep, suffixKeep, maskChar));
    }

    @Override
    public ValueSerializer<?> createContextual(SerializationContext prov, BeanProperty property) {
        if (property == null || property.getType().getRawClass() != String.class) {
            return prov.findPrimaryPropertySerializer(property == null ? String.class : property.getType().getRawClass(), property);
        }
        Sensitive sensitive = findSensitive(null, property);
        if (sensitive != null) {
            return new ReactiveSensitiveJacksonSerializer(sensitive);
        }
        return prov.findPrimaryPropertySerializer(property.getType(), property);
    }

    /**
     * 构建自动扫描 POJO 属性与 Java 21 {@code record} 组件 {@link Sensitive} 注解的 Jackson 模块。
     *
     * @return Jackson {@link SimpleModule}
     */
    public static SimpleModule module() {
        SimpleModule module = new SimpleModule("ChaosReactiveSensitiveMaskingModule");
        module.setSerializerModifier(new ValueSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(
                    SerializationConfig config,
                    tools.jackson.databind.BeanDescription.Supplier beanDesc,
                    List<BeanPropertyWriter> beanProperties) {
                for (BeanPropertyWriter writer : beanProperties) {
                    if (writer.getType().getRawClass() == String.class) {
                        Sensitive sensitive = findSensitive(beanDesc, writer);
                        if (sensitive != null) {
                            @SuppressWarnings("unchecked")
                            ValueSerializer<Object> assigned =
                                    (ValueSerializer<Object>) (ValueSerializer<?>) new ReactiveSensitiveJacksonSerializer(sensitive);
                            writer.assignSerializer(assigned);
                        }
                    }
                }
                return beanProperties;
            }
        });
        return module;
    }

    private static Sensitive findSensitive(tools.jackson.databind.BeanDescription.Supplier beanDesc, BeanProperty property) {
        Sensitive direct = property.getAnnotation(Sensitive.class);
        if (direct != null) {
            return direct;
        }
        Sensitive contextAnnotation = property.getContextAnnotation(Sensitive.class);
        if (contextAnnotation != null) {
            return contextAnnotation;
        }
        Class<?> declaring = beanDesc != null ? beanDesc.getBeanClass()
                : (property.getMember() != null ? property.getMember().getDeclaringClass() : null);
        if (declaring != null && declaring.isRecord() && declaring.getRecordComponents() != null) {
            String memberName = property.getMember() != null ? property.getMember().getName() : property.getName();
            for (RecordComponent rc : declaring.getRecordComponents()) {
                if (rc.getName().equals(property.getName()) || rc.getName().equals(memberName)) {
                    return rc.getAnnotation(Sensitive.class);
                }
            }
        }
        return null;
    }
}
