package com.chaos.ai.tool;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MethodToolCallbackTest {

    enum Priority { LOW, HIGH }

    record Filter(String keyword, int limit) {
    }

    record Order(String orderNo, String status) {
    }

    static class OrderTools {

        String cancelledReason;

        @AiTool(description = "按订单号查询订单")
        public Order order(@AiToolParam(description = "订单号") String orderNo) {
            return new Order(orderNo, "SHIPPED");
        }

        @AiTool(name = "cancel_order", description = "取消订单", confirm = true)
        public void cancel(String orderNo, @AiToolParam(required = false) String reason) {
            cancelledReason = reason;
        }

        @AiTool(description = "搜索")
        public String search(Filter filter, List<Priority> priorities, LocalDate since, boolean urgent) {
            return filter.keyword() + "/" + filter.limit() + "/" + priorities + "/" + since + "/" + urgent;
        }

        public String notATool() {
            return "";
        }
    }

    private final OrderTools target = new OrderTools();
    private final ToolRegistry registry = ToolRegistry.of(AnnotatedTools.from(target));

    @Test
    void shouldCollectAnnotatedMethodsWithSchemas() {
        assertThat(registry.all()).extracting(tool -> tool.spec().name())
                .containsExactlyInAnyOrder("order", "cancel_order", "search");
        ToolCallback order = registry.find("order").orElseThrow();
        assertThat(order.requiresConfirmation()).isFalse();
        assertThat(order.spec().description()).isEqualTo("按订单号查询订单");
        assertThat(order.spec().parametersJsonSchema())
                .contains("\"orderNo\":{\"type\":\"string\",\"description\":\"订单号\"}")
                .contains("\"required\":[\"orderNo\"]")
                .contains("\"additionalProperties\":false");
        assertThat(registry.find("cancel_order").orElseThrow().requiresConfirmation()).isTrue();
        assertThat(registry.find("cancel_order").orElseThrow().spec().parametersJsonSchema())
                .contains("\"required\":[\"orderNo\"]");
        assertThat(registry.find("search").orElseThrow().spec().parametersJsonSchema())
                .contains("\"filter\":{\"type\":\"object\",\"properties\":{\"keyword\":{\"type\":\"string\"},"
                        + "\"limit\":{\"type\":\"integer\"}},\"required\":[\"limit\"]}")
                .contains("\"priorities\":{\"type\":\"array\",\"items\":{\"type\":\"string\",\"enum\":[\"LOW\",\"HIGH\"]}}")
                .contains("\"since\":{\"type\":\"string\",\"format\":\"date\"}")
                .contains("\"urgent\":{\"type\":\"boolean\"}");
        assertThat(AnnotatedTools.hasTools(OrderTools.class)).isTrue();
        assertThat(AnnotatedTools.hasTools(String.class)).isFalse();
    }

    @Test
    void shouldConvertArgumentsAndResults() {
        assertThat(registry.find("order").orElseThrow().call("{\"orderNo\":\"1001\"}"))
                .isEqualTo("{\"orderNo\":\"1001\",\"status\":\"SHIPPED\"}");
        assertThat(registry.find("cancel_order").orElseThrow().call("{\"orderNo\":\"1001\"}"))
                .isEqualTo("{\"result\":\"ok\"}");
        assertThat(target.cancelledReason).isNull();
        assertThat(registry.find("search").orElseThrow().call(
                "{\"filter\":{\"keyword\":\"耳机\",\"limit\":5},\"priorities\":[\"HIGH\"],"
                        + "\"since\":\"2026-12-01\",\"urgent\":true}"))
                .isEqualTo("耳机/5/[HIGH]/2026-12-01/true");
    }

    @Test
    void invalidArgumentsShouldProduceMessagesForTheModel() {
        ToolCallback order = registry.find("order").orElseThrow();
        assertThatThrownBy(() -> order.call("{}"))
                .isInstanceOf(ToolArgumentException.class).hasMessageContaining("orderNo");
        assertThatThrownBy(() -> order.call("not json"))
                .isInstanceOf(ToolArgumentException.class).hasMessageContaining("JSON object");
        assertThatThrownBy(() -> registry.find("search").orElseThrow()
                .call("{\"filter\":{},\"priorities\":[\"MID\"],\"since\":\"x\",\"urgent\":true}"))
                .isInstanceOf(ToolArgumentException.class);
    }

    @Test
    void toolExceptionsShouldPropagateUnwrapped() {
        Object failing = new Object() {
            @AiTool(description = "总是失败")
            public String fail() {
                throw new IllegalStateException("boom");
            }
        };
        ToolCallback tool = AnnotatedTools.from(failing).getFirst();
        assertThatThrownBy(() -> tool.call("{}")).isInstanceOf(IllegalStateException.class).hasMessage("boom");
    }

    @Test
    void registryShouldRejectDuplicatesAndUnknownSelections() {
        assertThatThrownBy(() -> ToolRegistry.of(List.of(registry.find("order").orElseThrow(),
                registry.find("order").orElseThrow())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(registry.select(List.of("*"))).hasSize(3);
        assertThatThrownBy(() -> registry.select(List.of("missing"))).isInstanceOf(IllegalArgumentException.class);

        int[] loads = {0};
        ToolRegistry lazy = ToolRegistry.lazy(() -> {
            loads[0]++;
            return AnnotatedTools.from(target);
        });
        assertThat(loads[0]).isZero();
        lazy.find("order");
        lazy.all();
        assertThat(loads[0]).isEqualTo(1);
    }
}
