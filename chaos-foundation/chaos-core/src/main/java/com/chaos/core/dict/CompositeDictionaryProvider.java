package com.chaos.core.dict;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 按顺序组合多个字典来源，第一个返回非空结果的来源生效。
 *
 * @author Michael
 * @since 1.0.0
 */
public class CompositeDictionaryProvider implements DictionaryProvider {

    private final List<DictionaryProvider> providers;

    /**
     * 创建组合字典来源。
     *
     * @param providers 字典来源，按优先级排列
     */
    public CompositeDictionaryProvider(List<DictionaryProvider> providers) {
        this.providers = List.copyOf(providers);
    }

    @Override
    public List<DictItem> items(String type) {
        for (DictionaryProvider provider : providers) {
            List<DictItem> items = provider.items(type);
            if (!items.isEmpty()) {
                return items;
            }
        }
        return List.of();
    }

    @Override
    public Optional<String> label(String type, String code) {
        for (DictionaryProvider provider : providers) {
            Optional<String> label = provider.label(type, code);
            if (label.isPresent()) {
                return label;
            }
        }
        return Optional.empty();
    }

    @Override
    public List<DictItem> items(String type, String tenantId, Locale locale) {
        return providers.stream().map(provider -> provider.items(type, tenantId, locale))
                .filter(items -> !items.isEmpty()).findFirst().orElse(List.of());
    }

    @Override
    public Optional<String> label(String type, String code, String tenantId, Locale locale) {
        return providers.stream().map(provider -> provider.label(type, code, tenantId, locale))
                .flatMap(Optional::stream).findFirst();
    }
}
