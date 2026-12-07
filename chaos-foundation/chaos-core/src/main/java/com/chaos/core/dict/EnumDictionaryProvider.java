package com.chaos.core.dict;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 由 {@link DictEnum} 枚举提供的字典，排序号为枚举声明顺序。
 *
 * @author Michael
 * @since 1.0.0
 */
public class EnumDictionaryProvider implements DictionaryProvider {

    private final Map<String, List<DictItem>> dictionaries = new LinkedHashMap<>();

    private final Map<String, Map<String, String>> labels = new LinkedHashMap<>();

    /**
     * 创建枚举字典。
     *
     * @param enums 字典类型 → 实现 {@link DictEnum} 的枚举类
     * @throws IllegalArgumentException 类不是实现 {@link DictEnum} 的枚举，或编码重复
     */
    public EnumDictionaryProvider(Map<String, Class<?>> enums) {
        enums.forEach((type, enumClass) -> {
            if (!enumClass.isEnum() || !DictEnum.class.isAssignableFrom(enumClass)) {
                throw new IllegalArgumentException(enumClass.getName() + " must be an enum implementing DictEnum");
            }
            List<DictItem> items = new ArrayList<>();
            Map<String, String> byCode = new LinkedHashMap<>();
            Object[] constants = enumClass.getEnumConstants();
            for (int i = 0; i < constants.length; i++) {
                DictEnum constant = (DictEnum) constants[i];
                if (byCode.putIfAbsent(constant.code(), constant.label()) != null) {
                    throw new IllegalArgumentException("duplicate dict code " + constant.code() + " in " + enumClass.getName());
                }
                items.add(new DictItem(constant.code(), constant.label(), i));
            }
            items.sort(Comparator.comparingInt(DictItem::sort));
            dictionaries.put(type, List.copyOf(items));
            labels.put(type, Map.copyOf(byCode));
        });
    }

    @Override
    public List<DictItem> items(String type) {
        return dictionaries.getOrDefault(type, List.of());
    }

    @Override
    public Optional<String> label(String type, String code) {
        Map<String, String> byCode = labels.get(type);
        return byCode == null ? Optional.empty() : Optional.ofNullable(byCode.get(code));
    }
}
