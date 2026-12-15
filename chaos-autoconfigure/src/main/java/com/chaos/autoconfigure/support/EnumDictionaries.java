package com.chaos.autoconfigure.support;

import com.chaos.core.dict.EnumDictionaryProvider;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.util.ClassUtils;

/**
 * 按配置创建枚举字典，供 Servlet 与 WebFlux 装配共用。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class EnumDictionaries {

    private EnumDictionaries() {
    }

    /**
     * 创建枚举字典。
     *
     * @param property 配置项全名，用于错误提示
     * @param classNames 字典类型到枚举类全名的映射
     * @return 枚举字典
     * @throws ChaosDiagnosticException 枚举类不存在或不符合要求
     */
    public static EnumDictionaryProvider create(String property, Map<String, String> classNames) {
        Map<String, Class<?>> enums = new LinkedHashMap<>();
        classNames.forEach((type, className) -> {
            try {
                enums.put(type, ClassUtils.forName(className, EnumDictionaries.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError ex) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "字典 " + type + " 的枚举类不存在：" + className,
                        property + " 中的类名写错，或枚举已改名、移动",
                        "改为实现 DictEnum 的枚举类全名"), ex);
            }
        });
        try {
            return new EnumDictionaryProvider(enums);
        } catch (IllegalArgumentException ex) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of("枚举字典配置无效：" + ex.getMessage(),
                    property + " 登记的类必须是实现 DictEnum 的枚举，且编码不能重复",
                    "让枚举实现 com.chaos.core.dict.DictEnum，检查重复的 code()"), ex);
        }
    }
}
