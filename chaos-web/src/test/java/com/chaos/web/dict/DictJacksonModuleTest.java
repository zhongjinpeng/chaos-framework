package com.chaos.web.dict;

import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.context.RequestContext;
import com.chaos.core.dict.Dict;
import com.chaos.core.dict.DictEnum;
import com.chaos.core.dict.DictItem;
import com.chaos.core.dict.DictionaryProvider;
import com.chaos.core.dict.EnumDictionaryProvider;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

/**
 * 字典翻译：枚举字典、多租户与国际化透传组合来源、Jackson Label 输出及查询控制器测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class DictJacksonModuleTest {

    private final EnumDictionaryProvider enumDictionaryProvider =
            new EnumDictionaryProvider(Map.of("order_status", OrderStatus.class));

    private final DictionaryProvider tableDictionaryProvider = new DictionaryProvider() {
        @Override
        public List<DictItem> items(String type) {
            return items(type, "", Locale.SIMPLIFIED_CHINESE);
        }

        @Override
        public List<DictItem> items(String type, String tenantId, Locale locale) {
            if (!"gender".equals(type)) {
                return List.of();
            }
            boolean english = locale != null && "en".equalsIgnoreCase(locale.getLanguage());
            String prefix = (tenantId == null || tenantId.isBlank()) ? "" : tenantId + ":";
            return english
                    ? List.of(new DictItem("F", prefix + "Female", 1), new DictItem("M", prefix + "Male", 0))
                    : List.of(new DictItem("F", prefix + "女", 1), new DictItem("M", prefix + "男", 0));
        }
    };

    private final ContextAwareCompositeDictionaryProvider compositeProvider =
            new ContextAwareCompositeDictionaryProvider(List.of(enumDictionaryProvider, tableDictionaryProvider));

    private final ObjectMapper objectMapper = JsonMapper.builder()
            .addModule(new DictJacksonModule(compositeProvider))
            .build();

    private final DictionaryController controller = new DictionaryController(compositeProvider);

    @AfterEach
    void tearDown() {
        RequestContext.clear();
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void shouldAppendLabelForRecordComponents() throws Exception {
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        String json = objectMapper.writeValueAsString(new OrderView("A1", "PAID", "F"));

        assertThat(json).isEqualTo(
                "{\"orderNo\":\"A1\",\"status\":\"PAID\",\"statusLabel\":\"已支付\",\"gender\":\"F\",\"genderLabel\":\"女\"}");
    }

    @Test
    void shouldResolveTenantAndLocaleInDictJacksonAndDictionaryController() throws Exception {
        RequestContext.setTenantId("acme");
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        String json = objectMapper.writeValueAsString(new OrderView("A2", "PAID", "F"));
        assertThat(json).contains("\"genderLabel\":\"acme:Female\"");

        List<DictItem> items = controller.items("gender");
        assertThat(items).extracting(DictItem::label).containsExactly("acme:Female", "acme:Male");
    }

    @Test
    void shouldWriteNullLabelForUnknownOrNullCode() throws Exception {
        assertThat(objectMapper.writeValueAsString(new OrderView("A1", "UNKNOWN", null)))
                .contains("\"statusLabel\":null").contains("\"genderLabel\":null");
    }

    @Test
    void enumDictionaryShouldKeepDeclarationOrderAndRejectNonDictEnums() {
        assertThat(enumDictionaryProvider.items("order_status")).extracting(DictItem::code)
                .containsExactly("CREATED", "PAID");
        assertThatThrownBy(() -> new EnumDictionaryProvider(Map.of("bad", String.class)))
                .hasMessageContaining("DictEnum");
    }

    @Test
    void shouldResolveDictAnnotationFromRecordComponentEvenWithCustomAccessorOrRenamedJsonProperty() throws Exception {
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        String json = objectMapper.writeValueAsString(new CustomAccessorOrderRecord("  PAID  ", "F"));

        assertThat(json)
                .contains("\"status\":\"PAID\"")
                .contains("\"statusLabel\":\"已支付\"")
                .contains("\"user_gender\":\"F\"")
                .contains("\"user_genderLabel\":\"女\"");
    }

    record OrderView(String orderNo, @Dict("order_status") String status, @Dict("gender") String gender) {
    }

    record CustomAccessorOrderRecord(
            @Dict("order_status") String status,
            @com.fasterxml.jackson.annotation.JsonProperty("user_gender") @Dict("gender") String gender) {

        @Override
        public String status() {
            return status == null ? null : status.trim();
        }
    }

    enum OrderStatus implements DictEnum {
        CREATED("CREATED", "已创建"),
        PAID("PAID", "已支付");

        private final String code;
        private final String label;

        OrderStatus(String code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public String label() {
            return label;
        }
    }
}
