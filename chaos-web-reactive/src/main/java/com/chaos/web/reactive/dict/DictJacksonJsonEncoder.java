package com.chaos.web.reactive.dict;

import tools.jackson.databind.json.JsonMapper;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.dict.DictionaryProvider;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectWriter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.reactivestreams.Publisher;
import org.springframework.core.ResolvableType;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.http.MediaType;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.util.MimeType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 支持 {@code @Dict} 翻译的服务端 JSON 编码器。
 *
 * <p>租户取自 Reactor {@code Context} 中的请求快照，语言取自 {@code Accept-Language}。字典来源可能访问数据库或 Redis 时，
 * 序列化切换到弹性线程池，不阻塞 Netty 事件循环。使用 {@link ObjectMapper} 副本，不影响 {@code WebClient} 等其他序列化。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DictJacksonJsonEncoder extends JacksonJsonEncoder {

    private final boolean offload;

    /**
     * 创建编码器。
     *
     * @param jsonMapper 应用 JsonMapper，不会被修改（Jackson 3 映射器不可变，这里基于它重建）
     * @param dictionaryProvider 字典来源
     * @param offload 字典查询是否可能阻塞，为 {@code true} 时在弹性线程池序列化
     */
    public DictJacksonJsonEncoder(JsonMapper jsonMapper, DictionaryProvider dictionaryProvider, boolean offload) {
        super(jsonMapper.rebuild().addModule(new ReactiveDictJacksonModule(dictionaryProvider)).build());
        this.offload = offload;
    }

    @Override
    public Map<String, Object> getEncodeHints(ResolvableType actualType, ResolvableType elementType, MediaType mediaType,
            ServerHttpRequest request, ServerHttpResponse response) {
        Map<String, Object> hints = new HashMap<>(
                super.getEncodeHints(actualType, elementType, mediaType, request, response));
        List<Locale> locales = request.getHeaders().getAcceptLanguageAsLocales();
        hints.put(ReactiveDictJacksonModule.LOCALE_ATTRIBUTE, locales.isEmpty() ? Locale.getDefault() : locales.get(0));
        return hints;
    }

    @Override
    public Flux<DataBuffer> encode(Publisher<?> input, DataBufferFactory bufferFactory, ResolvableType elementType,
            MimeType mimeType, Map<String, Object> hints) {
        return Flux.deferContextual(context -> {
            Map<String, Object> enriched = new HashMap<>(hints == null ? Map.of() : hints);
            RequestContextSnapshot snapshot = context.getOrDefault(RequestContextSnapshot.class, null);
            if (snapshot != null) {
                enriched.put(ReactiveDictJacksonModule.TENANT_ATTRIBUTE, snapshot.tenantId());
            }
            return super.encode(offload ? offload(input) : input, bufferFactory, elementType, mimeType, enriched);
        });
    }

    /**
     * 父类按是否为 {@link Mono} 选择单值或数组编码，切换线程时必须保持类型。
     */
    private static Publisher<?> offload(Publisher<?> input) {
        return input instanceof Mono<?> mono
                ? mono.publishOn(Schedulers.boundedElastic())
                : Flux.from(input).publishOn(Schedulers.boundedElastic());
    }

    @Override
    protected ObjectWriter customizeWriter(ObjectWriter writer, MimeType mimeType, ResolvableType elementType,
            Map<String, Object> hints) {
        ObjectWriter customized = super.customizeWriter(writer, mimeType, elementType, hints);
        if (hints == null) {
            return customized;
        }
        return customized
                .withAttribute(ReactiveDictJacksonModule.TENANT_ATTRIBUTE,
                        hints.get(ReactiveDictJacksonModule.TENANT_ATTRIBUTE))
                .withAttribute(ReactiveDictJacksonModule.LOCALE_ATTRIBUTE,
                        hints.get(ReactiveDictJacksonModule.LOCALE_ATTRIBUTE));
    }
}
