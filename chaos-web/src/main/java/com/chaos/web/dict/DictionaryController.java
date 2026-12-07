package com.chaos.web.dict;

import com.chaos.core.context.RequestContext;
import com.chaos.core.dict.DictItem;
import com.chaos.core.dict.DictionaryProvider;
import java.util.List;
import java.util.Objects;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 字典查询接口，供前端渲染下拉框等选项：{@code GET /api/dicts/items?type=order_status}。
 *
 * <p>由 {@code chaos.web.dict.endpoint-enabled=true} 开启；自动结合当前请求租户与语言环境（{@code Accept-Language}）查询。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
@RequestMapping("/api/dicts")
public class DictionaryController {

    private final DictionaryProvider dictionaryProvider;

    /**
     * 创建字典查询接口。
     *
     * @param dictionaryProvider 字典来源
     */
    public DictionaryController(DictionaryProvider dictionaryProvider) {
        this.dictionaryProvider = Objects.requireNonNull(dictionaryProvider, "dictionaryProvider must not be null");
    }

    /**
     * 按当前租户与语言环境查询字典项。
     *
     * @param type 字典类型
     * @return 字典项，字典不存在时为空列表
     */
    @GetMapping("/items")
    public List<DictItem> items(@RequestParam("type") String type) {
        return dictionaryProvider.items(type, RequestContext.tenantId(), LocaleContextHolder.getLocale());
    }
}
