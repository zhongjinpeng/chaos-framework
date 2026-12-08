package com.chaos.web.reactive.dict;

import com.chaos.core.dict.Dict;
import com.chaos.core.dict.DictionaryProvider;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * WebFlux 字典翻译模块：标注 {@link Dict} 的字段在响应 JSON 中追加 {@code <字段名>Label}，输出与 Servlet 栈一致。
 *
 * <p>租户与语言来自 {@link DictJackson2JsonEncoder} 写入的序列化属性，不读取线程变量。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveDictJacksonModule extends SimpleModule {

    static final String TENANT_ATTRIBUTE = ReactiveDictJacksonModule.class.getName() + ".tenant";

    static final String LOCALE_ATTRIBUTE = ReactiveDictJacksonModule.class.getName() + ".locale";

    private static final long serialVersionUID = 1L;

    /**
     * 创建模块。
     *
     * @param dictionaryProvider 字典来源
     */
    public ReactiveDictJacksonModule(DictionaryProvider dictionaryProvider) {
        super("chaos-reactive-dict");
        Objects.requireNonNull(dictionaryProvider, "dictionaryProvider must not be null");
        setSerializerModifier(new BeanSerializerModifier() {

            private static final long serialVersionUID = 1L;

            @Override
            public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription description,
                    List<BeanPropertyWriter> properties) {
                properties.replaceAll(property -> {
                    Dict dict = findDict(description.getBeanClass(), property);
                    return dict == null ? property : new LabelWriter(property, dict.value(), dictionaryProvider);
                });
                return properties;
            }
        });
    }

    private static Dict findDict(Class<?> beanClass, BeanPropertyWriter property) {
        Dict dict = property.getAnnotation(Dict.class);
        if (dict != null || !beanClass.isRecord()) {
            return dict;
        }
        for (RecordComponent component : beanClass.getRecordComponents()) {
            if (component.getName().equals(property.getMember().getName())) {
                return component.getAnnotation(Dict.class);
            }
        }
        return null;
    }

    private static final class LabelWriter extends BeanPropertyWriter {

        private static final long serialVersionUID = 1L;

        private final String dictType;

        private final transient DictionaryProvider dictionaryProvider;

        private LabelWriter(BeanPropertyWriter base, String dictType, DictionaryProvider dictionaryProvider) {
            super(base);
            this.dictType = dictType;
            this.dictionaryProvider = dictionaryProvider;
        }

        @Override
        public void serializeAsField(Object bean, JsonGenerator generator, SerializerProvider provider)
                throws Exception {
            super.serializeAsField(bean, generator, provider);
            Object value = get(bean);
            String label = value == null ? null : dictionaryProvider.label(
                    dictType,
                    String.valueOf(value),
                    Objects.requireNonNullElse((String) provider.getAttribute(TENANT_ATTRIBUTE), ""),
                    (Locale) provider.getAttribute(LOCALE_ATTRIBUTE)).orElse(null);
            generator.writeStringField(getName() + "Label", label);
        }
    }
}
