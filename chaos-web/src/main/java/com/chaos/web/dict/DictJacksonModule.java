package com.chaos.web.dict;

import com.chaos.core.constant.ChaosJsonAttributes;
import com.chaos.core.context.RequestContext;
import com.chaos.core.dict.Dict;
import com.chaos.core.dict.DictionaryProvider;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.ValueSerializerModifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.context.i18n.LocaleContextHolder;

/**
 * 为标注 {@link Dict} 的字段追加 {@code <字段名>Label} 输出的 Jackson 模块。
 *
 * <p>注册为 Spring Bean 后由 Spring Boot 安装到应用的 ObjectMapper。字段值为 {@code null} 时 Label 也为 {@code null}；
 * 字段值不是字符串时按 {@code String.valueOf} 转为编码，并结合当前 {@link RequestContext#tenantId()} 与
 * {@link LocaleContextHolder#getLocale()} 查询多租户与国际化字典文案。兼容普通 POJO 与 Java 21 {@code record}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DictJacksonModule extends SimpleModule {

    /**
     * 创建模块。
     *
     * @param dictionaryProvider 字典来源
     */
    public DictJacksonModule(DictionaryProvider dictionaryProvider) {
        super("chaos-dict");
        Objects.requireNonNull(dictionaryProvider, "dictionaryProvider must not be null");
        setSerializerModifier(new ValueSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(SerializationConfig config, tools.jackson.databind.BeanDescription.Supplier description,
                    List<BeanPropertyWriter> properties) {
                List<BeanPropertyWriter> changed = new ArrayList<>(properties.size());
                for (BeanPropertyWriter property : properties) {
                    Dict dict = findDict(description, property);
                    changed.add(dict == null ? property : new DictLabelWriter(property, dict.value(), dictionaryProvider));
                }
                return changed;
            }
        });
    }

    private static Dict findDict(tools.jackson.databind.BeanDescription.Supplier description, BeanPropertyWriter property) {
        Dict direct = property.getAnnotation(Dict.class);
        if (direct != null) {
            return direct;
        }
        Dict contextAnnotation = property.getContextAnnotation(Dict.class);
        if (contextAnnotation != null) {
            return contextAnnotation;
        }
        Class<?> beanClass = description != null ? description.getBeanClass()
                : (property.getMember() != null ? property.getMember().getDeclaringClass() : null);
        if (beanClass != null && beanClass.isRecord()) {
            RecordComponent[] components = beanClass.getRecordComponents();
            if (components != null) {
                String memberName = property.getMember() != null ? property.getMember().getName() : property.getName();
                for (RecordComponent component : components) {
                    if (component.getName().equals(property.getName()) || component.getName().equals(memberName)) {
                        return component.getAnnotation(Dict.class);
                    }
                }
            }
        }
        return null;
    }

    /**
     * 先输出原字段，再输出 Label 字段。
     */
    private static final class DictLabelWriter extends BeanPropertyWriter {

        private final String dictType;

        private final String labelName;

        private final DictionaryProvider dictionaryProvider;

        DictLabelWriter(BeanPropertyWriter base, String dictType, DictionaryProvider dictionaryProvider) {
            super(base);
            this.dictType = dictType;
            this.labelName = base.getName() + "Label";
            this.dictionaryProvider = dictionaryProvider;
        }

        @Override
        public void serializeAsProperty(Object bean, JsonGenerator generator, SerializationContext provider) throws Exception {
            super.serializeAsProperty(bean, generator, provider);
            if (Boolean.TRUE.equals(provider.getAttribute(ChaosJsonAttributes.RAW_VALUES))) {
                return;
            }
            Object value = get(bean);
            String label = value == null
                    ? null
                    : dictionaryProvider.label(
                                    dictType,
                                    String.valueOf(value),
                                    RequestContext.tenantId(),
                                    LocaleContextHolder.getLocale())
                            .orElse(null);
            generator.writeStringProperty(labelName, label);
        }
    }
}
