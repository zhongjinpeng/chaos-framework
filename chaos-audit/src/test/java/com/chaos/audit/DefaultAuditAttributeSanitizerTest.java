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
}
