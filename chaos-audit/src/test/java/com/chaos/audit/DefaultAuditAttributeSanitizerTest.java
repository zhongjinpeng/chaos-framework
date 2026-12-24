package com.chaos.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 默认审计属性脱敏器测试。
 */
class DefaultAuditAttributeSanitizerTest {

    private final DefaultAuditAttributeSanitizer sanitizer = new DefaultAuditAttributeSanitizer();

    /**
     * 敏感属性名（包含匹配与精确匹配）应脱敏。
     */
    @Test
    void shouldMaskSensitiveKeys() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("password", "123456");
        attributes.put("access_token", "abc");
        attributes.put("sms-code", "8888");
        attributes.put("code", "oauth-code");

        assertThat(sanitizer.sanitize(attributes)).containsOnly(
                Map.entry("password", "******"),
                Map.entry("access_token", "******"),
                Map.entry("sms-code", "******"),
                Map.entry("code", "******"));
    }

    /**
     * orderCode、errorCode 等业务字段不应被误伤。
     */
    @Test
    void shouldNotMaskBusinessCodeFields() {
        Map<String, String> result = sanitizer.sanitize(Map.of("orderCode", "SO-1", "errorCode", "E1"));

        assertThat(result).containsEntry("orderCode", "SO-1").containsEntry("errorCode", "E1");
    }

    /**
     * 属性名不敏感但值是凭据时同样脱敏。
     */
    @Test
    void shouldMaskCredentialLikeValues() {
        Map<String, String> result = sanitizer.sanitize(Map.of(
                "detail", "Bearer abc.def",
                "raw", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.sig"));

        assertThat(result.values()).containsOnly("******");
    }

    /**
     * changes 等 JSON 结构字符串内部的敏感字段与 DataChange.FieldChange 差量值应递归脱敏且保持合法 JSON。
     */
    @Test
    void shouldRecursivelyMaskSensitiveFieldsInsideChangesJson() {
        String changesJson = """
                [{"entity":"User","entityId":"1001","type":"UPDATE","fields":[
                  {"field":"password","before":"oldPass123","after":"newPass456"},
                  {"field":"orderCode","before":"SO-1","after":"SO-2"}
                ]}]""";
        String nestedJson = "{\"auth\":{\"client_secret\":\"topSecret\",\"note\":\"Bearer tok123\",\"count\":2,\"empty\":null}}";

        Map<String, String> sanitized = sanitizer.sanitize(Map.of(
                AuditAttributeKeys.CHANGES, changesJson,
                "payload", nestedJson));

        assertThat(sanitized.get(AuditAttributeKeys.CHANGES))
                .contains("\"field\":\"password\",\"before\":\"******\",\"after\":\"******\"")
                .contains("\"field\":\"orderCode\",\"before\":\"SO-1\",\"after\":\"SO-2\"")
                .doesNotContain("oldPass123")
                .doesNotContain("newPass456");
        assertThat(sanitized.get("payload"))
                .contains("\"client_secret\":\"******\"")
                .contains("\"note\":\"******\"")
                .contains("\"count\":2")
                .contains("\"empty\":null")
                .doesNotContain("topSecret");
    }

    /**
     * 超深嵌套的 JSON（例如登录失败时攻击者把用户名写成 {@code [[[[...]]]]}）不能撑爆调用栈，整段按敏感值掩码。
     */
    @Test
    void shouldMaskDeeplyNestedJsonWithoutStackOverflow() {
        String deep = "[".repeat(50_000) + "]".repeat(50_000);
        String moderatelyDeep = "[".repeat(JsonValueSanitizer.MAX_DEPTH + 1) + "{\"password\":\"p\"}"
                + "]".repeat(JsonValueSanitizer.MAX_DEPTH + 1);

        Map<String, String> sanitized = sanitizer.sanitize(Map.of("username", deep, "payload", moderatelyDeep));

        assertThat(sanitized.get("username")).isEqualTo(DefaultAuditAttributeSanitizer.DEFAULT_MASK_VALUE);
        assertThat(sanitized.get("payload")).isEqualTo(DefaultAuditAttributeSanitizer.DEFAULT_MASK_VALUE);
    }

    /**
     * 嵌套深度在上限内的 JSON 照常解析脱敏。
     */
    @Test
    void shouldStillSanitizeJsonWithinDepthLimit() {
        String nested = "[".repeat(JsonValueSanitizer.MAX_DEPTH - 1) + "{\"password\":\"p\"}"
                + "]".repeat(JsonValueSanitizer.MAX_DEPTH - 1);

        String result = sanitizer.sanitize(Map.of("payload", nested)).get("payload");

        assertThat(result).contains("\"password\":\"******\"").doesNotContain("\"p\"");
    }

    /**
     * 一次性口令、恢复码、会话标识等同样是凭证；手机号、证件号保留首尾便于定位。
     */
    @Test
    void shouldMaskOneTimeCodesAndPartiallyMaskPersonalIdentifiers() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("totpCode", "123456");
        attributes.put("recovery_code", "abcd-efgh");
        attributes.put("emailCode", "8888");
        attributes.put("salt", "x");
        attributes.put("phone", "13812345678");
        attributes.put("idCardNo", "110101199003071234");
        attributes.put("orderCode", "SO-1");

        assertThat(sanitizer.sanitize(attributes)).containsOnly(
                Map.entry("totpCode", "******"),
                Map.entry("recovery_code", "******"),
                Map.entry("emailCode", "******"),
                Map.entry("salt", "******"),
                Map.entry("phone", "138****5678"),
                Map.entry("idCardNo", "110***********1234"),
                Map.entry("orderCode", "SO-1"));
    }

    /**
     * 个人标识打码可以关闭；自由文本里的长数字串按同样规则打码。
     */
    @Test
    void personalIdentifierMaskingCanBeDisabledAndFreeTextDigitsAreMasked() {
        DefaultAuditAttributeSanitizer plain = new DefaultAuditAttributeSanitizer(
                DefaultAuditAttributeSanitizer.DEFAULT_SENSITIVE_KEYWORDS,
                DefaultAuditAttributeSanitizer.DEFAULT_EXACT_SENSITIVE_KEYS,
                java.util.List.of(),
                DefaultAuditAttributeSanitizer.DEFAULT_MASK_VALUE);

        assertThat(plain.sanitize(Map.of("phone", "13812345678"))).containsEntry("phone", "13812345678");
        assertThat(DefaultAuditAttributeSanitizer.maskLongDigitRuns("手机号 13812345678 已注册，订单 A-1024"))
                .isEqualTo("手机号 138****5678 已注册，订单 A-1024");
        assertThat(DefaultAuditAttributeSanitizer.maskLongDigitRuns(null)).isNull();
    }
}
