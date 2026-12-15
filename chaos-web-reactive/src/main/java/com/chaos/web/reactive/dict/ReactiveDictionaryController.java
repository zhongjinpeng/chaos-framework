package com.chaos.web.reactive.dict;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.dict.DictItem;
import com.chaos.core.dict.DictionaryProvider;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 字典查询接口：{@code GET /api/dicts/items?type=order_status}，契约与 Servlet 栈一致。
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
@RequestMapping("/api/dicts")
public class ReactiveDictionaryController {

    private final DictionaryProvider dictionaryProvider;

    /**
     * 创建字典查询接口。
     *
     * @param dictionaryProvider 字典来源
     */
    public ReactiveDictionaryController(DictionaryProvider dictionaryProvider) {
        this.dictionaryProvider = Objects.requireNonNull(dictionaryProvider, "dictionaryProvider must not be null");
    }

    /**
     * 按当前租户与语言环境查询字典项。
     *
     * @param type 字典类型
     * @param locale 请求语言
     * @return 字典项，字典不存在时为空列表
     */
    @GetMapping("/items")
    public Mono<List<DictItem>> items(@RequestParam("type") String type, Locale locale) {
        return ReactiveRequestContext.current()
                .map(RequestContextSnapshot::tenantId)
                .defaultIfEmpty("")
                .flatMap(tenantId -> Mono.fromCallable(() -> dictionaryProvider.items(type, tenantId, locale))
                        .subscribeOn(Schedulers.boundedElastic()));
    }
}
