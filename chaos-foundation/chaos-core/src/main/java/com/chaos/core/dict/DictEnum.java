package com.chaos.core.dict;

import com.chaos.core.annotation.Beta;

/**
 * 可作为字典的枚举。在配置 {@code chaos.web.dict.enums} 中登记后，由 {@link EnumDictionaryProvider} 提供字典项。
 *
 * <p>{@link #code()} 是存库与接口传输的值，不要用 {@code name()} 或 {@code ordinal()} 代替：
 * 枚举改名或调整顺序都会让存量数据失效。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface DictEnum {

    /**
     * 编码。
     *
     * @return 编码
     */
    String code();

    /**
     * 展示文案。
     *
     * @return 文案
     */
    String label();
}
