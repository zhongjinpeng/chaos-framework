package com.chaos.core.dict;

import com.chaos.core.annotation.Beta;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 字典数据来源。
 *
 * <p>框架提供 {@link EnumDictionaryProvider}；数据库字典表等来源由业务实现并注册为 Bean，
 * 实现应自行缓存（序列化每个 {@link Dict} 字段都会调用 {@link #label(String, String)}）。
 * 存在多个实现时按 Bean 顺序依次查询，第一个返回非空结果的生效。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface DictionaryProvider {

    /**
     * 查询字典项。
     *
     * @param type 字典类型
     * @return 按 sort 升序的字典项；本来源没有该字典时返回空列表
     */
    List<DictItem> items(String type);

    /**
     * 按租户与语言环境查询字典项。默认退化为与租户/语言无关的 {@link #items(String)}。
     *
     * @param type 字典类型
     * @param tenantId 租户标识，可为空字符串
     * @param locale 语言环境，可为 {@code null}
     * @return 按 sort 升序的字典项
     */
    default List<DictItem> items(String type, String tenantId, Locale locale) {
        return items(type);
    }

    /**
     * 查询编码对应的文案。默认实现遍历 {@link #items(String)}，数据量大的来源应覆盖为按编码直接查找。
     *
     * @param type 字典类型
     * @param code 编码
     * @return 文案
     */
    default Optional<String> label(String type, String code) {
        return items(type).stream().filter(item -> item.code().equals(code)).map(DictItem::label).findFirst();
    }

    /**
     * 按租户与语言环境查询编码对应的文案。
     *
     * @param type 字典类型
     * @param code 编码
     * @param tenantId 租户标识，可为空字符串
     * @param locale 语言环境，可为 {@code null}
     * @return 文案
     */
    default Optional<String> label(String type, String code, String tenantId, Locale locale) {
        return items(type, tenantId, locale).stream()
                .filter(item -> item.code().equals(code))
                .map(DictItem::label)
                .findFirst();
    }

    /**
     * 根据字典文案反查编码（供 Excel 导入等场景将展示值还原为存储编码）。
     *
     * @param type 字典类型
     * @param label 展示文案
     * @param tenantId 租户标识，可为空字符串
     * @param locale 语言环境，可为 {@code null}
     * @return 匹配的字典编码
     */
    default Optional<String> codeByLabel(String type, String label, String tenantId, Locale locale) {
        if (label == null || label.isBlank()) {
            return Optional.empty();
        }
        return items(type, tenantId, locale).stream()
                .filter(item -> label.equals(item.label()) || label.equals(item.code()))
                .map(DictItem::code)
                .findFirst();
    }
}
