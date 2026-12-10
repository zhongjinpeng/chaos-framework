package com.chaos.autoconfigure.web.reactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.dict.Dict;
import com.chaos.core.dict.DictItem;
import com.chaos.core.dict.DictionaryProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.codec.CodecsAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.reactive.WebFluxAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

/**
 * WebFlux 字典翻译端到端测试。
 */
class ReactiveDictionaryIntegrationTest {

    private final AtomicReference<String> lookupThread = new AtomicReference<>();

    private final ReactiveWebApplicationContextRunner runner = new ReactiveWebApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("org.springframework.cloud.gateway"))
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, CodecsAutoConfiguration.class,
                    WebFluxAutoConfiguration.class, ChaosWebReactiveAutoConfiguration.class))
            .withPropertyValues("chaos.security.enabled=false")
            .withBean(OrderController.class)
            .withBean("tenantFilter", WebFilter.class, () -> (exchange, chain) -> chain.filter(exchange)
                    .contextWrite(context -> context.put(RequestContextSnapshot.class,
                            new RequestContextSnapshot("t1", "s1", "tenant-a", "u1", "app"))))
            .withBean(DictionaryProvider.class, () -> new DictionaryProvider() {
                @Override
                public List<DictItem> items(String type) {
                    return List.of();
                }

                @Override
                public List<DictItem> items(String type, String tenantId, Locale locale) {
                    lookupThread.set(Thread.currentThread().getName());
                    return List.of(new DictItem("PAID", tenantId + "/" + locale.getLanguage(), 1));
                }
            });

    @Test
    void shouldTranslateResponseOffEventLoopWithoutTouchingSharedMapper() {
        runner.withPropertyValues("chaos.web.dict.endpoint-enabled=true").run(context -> {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            client.get().uri("/orders/1").header("Accept-Language", "en").exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.data.status").isEqualTo("PAID")
                    .jsonPath("$.data.statusLabel").isEqualTo("tenant-a/en");
            assertThat(lookupThread.get()).startsWith("boundedElastic");

            client.get().uri("/api/dicts/items?type=order_status").header("Accept-Language", "fr").exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.data[0].label").isEqualTo("tenant-a/fr");

            assertThat(context.getBean(ObjectMapper.class).writeValueAsString(new OrderView("PAID")))
                    .doesNotContain("statusLabel");
        });
    }

    @Test
    void shouldNotTranslateWhenDisabled() {
        runner.withPropertyValues("chaos.web.dict.enabled=false").run(context ->
                WebTestClient.bindToApplicationContext(context).build().get().uri("/orders/1").exchange()
                        .expectBody().jsonPath("$.data.statusLabel").doesNotExist());
    }

    record OrderView(@Dict("order_status") String status) {
    }

    @RestController
    static class OrderController {

        @GetMapping("/orders/1")
        Mono<OrderView> order() {
            return Mono.just(new OrderView("PAID"));
        }
    }
}
