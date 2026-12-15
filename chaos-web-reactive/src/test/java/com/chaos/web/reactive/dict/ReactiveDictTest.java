package com.chaos.web.reactive.dict;

import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.dict.Dict;
import com.chaos.core.dict.DictItem;
import com.chaos.core.dict.DictionaryProvider;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * WebFlux 字典翻译编码器与查询接口测试。
 */
class ReactiveDictTest {

    private final AtomicReference<String> lookupThread = new AtomicReference<>();

    private final DictionaryProvider dictionary = new DictionaryProvider() {
        @Override
        public List<DictItem> items(String type) {
            return List.of();
        }

        @Override
        public List<DictItem> items(String type, String tenantId, Locale locale) {
            lookupThread.set(Thread.currentThread().getName());
            return List.of(new DictItem("PAID", type + "/" + tenantId + "/" + locale.getLanguage(), 1));
        }
    };

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldAppendLabelsForBeansRecordsAndLists(boolean offload) {
        WebTestClient client = client(offload);
        client.get().uri("/record").header("Accept-Language", "en").exchange().expectBody()
                .json("{\"status\":\"PAID\",\"statusLabel\":\"order_status/t/en\"}");
        client.get().uri("/beans").header("Accept-Language", "fr").exchange().expectBody()
                .jsonPath("$[0].statusLabel").isEqualTo("order_status/t/fr")
                .jsonPath("$[1].statusLabel").isEmpty()
                .jsonPath("$[2].statusLabel").isEmpty();
        assertThat(lookupThread.get().startsWith("boundedElastic")).isEqualTo(offload);
    }

    @Test
    void shouldQueryItemsByTenantAndLocale() {
        client(false).get().uri("/api/dicts/items?type=order_status").header("Accept-Language", "de").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$[0].label").isEqualTo("order_status/t/de");
        assertThat(lookupThread.get()).startsWith("boundedElastic");
    }

    private WebTestClient client(boolean offload) {
        WebFilter tenant = (exchange, chain) -> chain.filter(exchange).contextWrite(context -> context.put(
                RequestContextSnapshot.class, new RequestContextSnapshot("trace", "span", "t", "u", "app")));
        return WebTestClient.bindToController(new SampleController(), new ReactiveDictionaryController(dictionary))
                .httpMessageCodecs(codecs -> codecs.defaultCodecs().jacksonJsonEncoder(
                        new DictJacksonJsonEncoder(new JsonMapper(), dictionary, offload)))
                .webFilter(tenant)
                .build();
    }

    record OrderRecord(@Dict("order_status") String status) {
    }

    static class OrderBean {

        @Dict("order_status")
        private final String status;

        OrderBean(String status) {
            this.status = status;
        }

        public String getStatus() {
            return status;
        }
    }

    @RestController
    static class SampleController {

        @GetMapping("/record")
        Mono<OrderRecord> record() {
            return Mono.just(new OrderRecord("PAID"));
        }

        @GetMapping("/beans")
        Flux<OrderBean> beans() {
            return Flux.just(new OrderBean("PAID"), new OrderBean("UNKNOWN"), new OrderBean(null));
        }
    }
}
