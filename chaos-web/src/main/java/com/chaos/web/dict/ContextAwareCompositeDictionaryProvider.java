package com.chaos.web.dict;

import com.chaos.core.annotation.Beta;
import com.chaos.core.dict.CompositeDictionaryProvider;
import com.chaos.core.dict.DictItem;
import com.chaos.core.dict.DictionaryProvider;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 透传租户与语言环境（{@link Locale}）的组合字典提供者。
 *
 * <p>基类 {@link CompositeDictionaryProvider} 只覆盖了无上下文单参/双参方法；
 * 本类在此基础上按注册顺序完整转发 {@code tenantId} 与 {@code locale}，确保多租户自定义字典和国际化字典生效。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class ContextAwareCompositeDictionaryProvider extends CompositeDictionaryProvider {

    private final List<DictionaryProvider> orderedProviders;

    /**
     * 创建支持租户与语言透传的组合字典来源。
     *
     * @param providers 按优先级排列的字典来源
     */
    public ContextAwareCompositeDictionaryProvider(List<DictionaryProvider> providers) {
        super(providers);
        this.orderedProviders = List.copyOf(providers);
    }

    @Override
    public List<DictItem> items(String type, String tenantId, Locale locale) {
        for (DictionaryProvider provider : orderedProviders) {
            List<DictItem> items = provider.items(type, tenantId, locale);
            if (!items.isEmpty()) {
                return items;
            }
        }
        return List.of();
    }

    @Override
    public Optional<String> label(String type, String code, String tenantId, Locale locale) {
        for (DictionaryProvider provider : orderedProviders) {
            Optional<String> label = provider.label(type, code, tenantId, locale);
            if (label.isPresent()) {
                return label;
            }
        }
        return Optional.empty();
    }
}
