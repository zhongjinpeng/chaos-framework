package com.chaos.excel.mapping;

import com.chaos.core.context.RequestContext;
import com.chaos.core.dict.DictEnum;
import com.chaos.core.dict.DictionaryProvider;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Excel 导入导出数据字典转换桥接器（无 Spring 依赖）。
 *
 * <p>基于 {@code chaos-core} 的 {@link DictionaryProvider} 与 {@link RequestContext#tenantId()}：
 * <ul>
 *     <li>导出阶段（{@link #resolveExportValue}）：将字段存储编码（如 {@code PAID} 或 {@code 1}）转换为字典展示文案（如 {@code 已支付}）；</li>
 *     <li>导入阶段（{@link #resolveImportValue}）：将单元格展示文案（如 {@code 已支付}）或编码反查为存储编码，若字典已定义且匹配失败则抛出 {@link RowMappingException}。</li>
 * </ul>
 * </p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ExcelDictionaryBridge {

    private static volatile Supplier<List<DictionaryProvider>> globalProviderSource = List::of;

    private static final ThreadLocal<List<DictionaryProvider>> SCOPED_PROVIDERS = new ThreadLocal<>();

    private ExcelDictionaryBridge() {
    }

    /**
     * 注册全局字典提供者来源（通常由自动装配接入容器中的有序 {@link DictionaryProvider} Bean）。
     *
     * @param providerSource 字典提供者供应函数，不可为 {@code null}
     */
    public static void registerProviderSource(Supplier<List<DictionaryProvider>> providerSource) {
        globalProviderSource = Objects.requireNonNull(providerSource, "providerSource must not be null");
    }

    /**
     * 注册一组固定的全局字典提供者（适合非 Spring 环境或单元测试）。
     *
     * @param providers 字典提供者列表
     */
    public static void registerProviders(List<DictionaryProvider> providers) {
        List<DictionaryProvider> snapshot = providers == null ? List.of() : List.copyOf(providers);
        globalProviderSource = () -> snapshot;
    }

    /**
     * 清空全局与当前线程的字典提供者配置。
     */
    public static void clearProviders() {
        globalProviderSource = List::of;
        SCOPED_PROVIDERS.remove();
    }

    /**
     * 在当前线程临时绑定一组字典提供者并执行回调，执行完毕后自动恢复。
     *
     * @param providers 临时字典提供者列表
     * @param action 待执行逻辑
     * @param <R> 返回值类型
     * @return 回调执行结果
     */
    public static <R> R withProviders(List<DictionaryProvider> providers, Supplier<R> action) {
        Objects.requireNonNull(action, "action must not be null");
        List<DictionaryProvider> previous = SCOPED_PROVIDERS.get();
        SCOPED_PROVIDERS.set(providers == null ? List.of() : List.copyOf(providers));
        try {
            return action.get();
        } finally {
            if (previous == null) {
                SCOPED_PROVIDERS.remove();
            } else {
                SCOPED_PROVIDERS.set(previous);
            }
        }
    }

    /**
     * 将导出字段值按字典类型转换为展示文案。
     *
     * @param dictType 字典类型编码
     * @param rawValue 字段原始值
     * @return 匹配到的展示文案；未配置字典或未匹配到时返回原值（{@link DictEnum} 默认返回 {@link DictEnum#label()}）
     */
    public static Object resolveExportValue(String dictType, Object rawValue) {
        if (rawValue == null || dictType == null || dictType.isBlank()) {
            return rawValue;
        }
        String code = extractCode(rawValue);
        String tenantId = currentTenantId();
        Locale locale = Locale.getDefault();
        for (DictionaryProvider provider : activeProviders()) {
            Optional<String> label = provider.label(dictType, code, tenantId, locale);
            if (label.isPresent()) {
                return label.get();
            }
        }
        if (rawValue instanceof DictEnum dictEnum) {
            return dictEnum.label();
        }
        return rawValue;
    }

    /**
     * 将导入单元格按字典类型反查为目标字段值。
     *
     * @param cell 原始单元格值
     * @param column 列绑定元数据
     * @param rowNumber Excel 行号（从 1 开始）
     * @return 转换后的 Java 字段值
     */
    public static Object resolveImportValue(CellValue cell, ColumnBinding column, int rowNumber) {
        String dictType = column.dictType();
        if (dictType == null || dictType.isBlank()
                || cell.kind() == CellKind.FORMULA
                || cell.kind() == CellKind.ERROR) {
            return ConverterRegistry.convert(cell, column.field().getType(), column);
        }
        String input = normalizeCellText(cell);
        String tenantId = currentTenantId();
        Locale locale = Locale.getDefault();
        boolean dictDefined = false;
        for (DictionaryProvider provider : activeProviders()) {
            Optional<String> matchedCode = provider.codeByLabel(dictType, input, tenantId, locale);
            if (matchedCode.isPresent()) {
                return convertResolvedCode(matchedCode.get(), column, rowNumber, input);
            }
            if (!provider.items(dictType, tenantId, locale).isEmpty()) {
                dictDefined = true;
            }
        }
        Class<?> targetType = column.field().getType();
        if (targetType.isEnum() && DictEnum.class.isAssignableFrom(targetType)) {
            dictDefined = true;
            Object matchedEnum = matchDictEnumConstant(targetType, input);
            if (matchedEnum != null) {
                return matchedEnum;
            }
        }
        if (dictDefined) {
            throw new RowMappingException(
                    RowMappingException.CODE_DICT,
                    column.name(),
                    column.index(),
                    input,
                    "第 " + rowNumber + " 行列 [" + column.name() + "] 字典值无效：" + input + "（字典：" + dictType + "）");
        }
        return ConverterRegistry.convert(cell, targetType, column);
    }

    private static Object convertResolvedCode(String code, ColumnBinding column, int rowNumber, String rawInput) {
        Class<?> targetType = column.field().getType();
        if (targetType.isEnum() && DictEnum.class.isAssignableFrom(targetType)) {
            Object matchedEnum = matchDictEnumConstant(targetType, code);
            if (matchedEnum != null) {
                return matchedEnum;
            }
            throw new RowMappingException(
                    RowMappingException.CODE_DICT,
                    column.name(),
                    column.index(),
                    rawInput,
                    "第 " + rowNumber + " 行列 [" + column.name() + "] 字典编码无法映射至枚举：" + code);
        }
        return ConverterRegistry.convert(CellValue.text(code), targetType, column);
    }

    private static Object matchDictEnumConstant(Class<?> enumType, String token) {
        Object[] constants = enumType.getEnumConstants();
        if (constants == null) {
            return null;
        }
        for (Object constant : constants) {
            DictEnum dictEnum = (DictEnum) constant;
            if (token.equals(dictEnum.code())
                    || token.equals(dictEnum.label())
                    || token.equals(((Enum<?>) constant).name())) {
                return constant;
            }
        }
        return null;
    }

    private static String normalizeCellText(CellValue cell) {
        if (cell.kind() == CellKind.NUMBER && cell.numberValue() != null
                && (cell.formattedValue() == null || cell.formattedValue().isBlank())) {
            return cell.numberValue().stripTrailingZeros().toPlainString();
        }
        return cell.displayValue().strip();
    }

    private static String extractCode(Object rawValue) {
        if (rawValue instanceof DictEnum dictEnum) {
            return dictEnum.code();
        }
        if (rawValue instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        return String.valueOf(rawValue);
    }

    private static String currentTenantId() {
        String tenantId = RequestContext.tenantId();
        return tenantId == null ? "" : tenantId;
    }

    private static List<DictionaryProvider> activeProviders() {
        List<DictionaryProvider> scoped = SCOPED_PROVIDERS.get();
        if (scoped != null) {
            return scoped;
        }
        List<DictionaryProvider> global = globalProviderSource.get();
        return global == null ? List.of() : global;
    }
}
