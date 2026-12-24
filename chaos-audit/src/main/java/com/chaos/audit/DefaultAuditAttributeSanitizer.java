package com.chaos.audit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 默认审计扩展属性脱敏器。
 *
 * <p>匹配规则（任一命中即脱敏）：</p>
 * <ol>
 *     <li><b>包含匹配</b>：属性名去掉 {@code _ - .} 并转小写后包含敏感关键字，例如 {@code accessToken}、
 *     {@code client_secret}、{@code sms-code}。</li>
 *     <li><b>精确匹配</b>：属性名规范化后完全等于短关键字，例如 OAuth2 授权码参数 {@code code}、{@code pin}。
 *     原实现把 {@code code} 当作包含匹配，{@code orderCode}、{@code errorCode} 等业务字段被误伤。</li>
 *     <li><b>值特征</b>：属性值形如 {@code Bearer xxx}、{@code Basic xxx} 或 JWT，
 *     即便属性名不敏感也脱敏。原实现只看属性名，{@code detail=Bearer eyJ...} 会原样落库。</li>
 *     <li><b>个人标识</b>：属性名包含 {@code phone}、{@code mobile}、{@code idCard} 等关键字时部分打码，
 *     保留前 3 位和后 4 位。</li>
 * </ol>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DefaultAuditAttributeSanitizer implements AuditAttributeSanitizer {

    /**
     * 默认包含匹配的敏感关键字（按规范化后的属性名匹配）。
     */
    public static final List<String> DEFAULT_SENSITIVE_KEYWORDS = List.of(
            "password",
            "passwd",
            "token",
            "secret",
            "credential",
            "authorization",
            "cookie",
            "privatekey",
            "apikey",
            "smscode",
            "verifycode",
            "verificationcode",
            "captcha",
            "authcode",
            "totp",
            "otpcode",
            "mfacode",
            "emailcode",
            "mailcode",
            "recoverycode",
            "backupcode",
            "passcode",
            "sessionid",
            "signature"
    );

    /**
     * 默认精确匹配的短敏感属性名，避免包含匹配误伤业务字段。
     */
    public static final Set<String> DEFAULT_EXACT_SENSITIVE_KEYS =
            Set.of("code", "pin", "otp", "cvv", "pwd", "salt", "sign", "sid", "jsessionid");

    /**
     * 默认按个人标识部分打码的属性名关键字（包含匹配）：手机号、证件号、银行卡号保留前 3 位和后 4 位。
     *
     * <p>这类值在审计里有定位价值（哪个手机号在登录），整体打码会让审计失去意义，所以只打中间部分。</p>
     *
     * @since 4.4.0
     */
    public static final List<String> DEFAULT_PERSONAL_IDENTIFIER_KEYWORDS = List.of(
            "phone", "mobile", "idcard", "idno", "idnumber", "identityno", "identitycard", "certno", "bankcard",
            "cardno");

    /**
     * 默认脱敏占位值。
     */
    public static final String DEFAULT_MASK_VALUE = "******";

    private static final Pattern BEARER_OR_BASIC = Pattern.compile("^(?i)(bearer|basic)\\s+\\S+.*$");

    private static final Pattern LONG_DIGIT_RUN = Pattern.compile("(?<![0-9])[0-9]{7,}[0-9Xx]?(?![0-9])");

    private static final Pattern JWT = Pattern.compile("^eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*$");

    private final List<String> sensitiveKeywords;

    private final Set<String> exactSensitiveKeys;

    private final String maskValue;

    private final List<String> personalIdentifierKeywords;

    /**
     * 使用默认敏感字段关键字创建脱敏器。
     */
    public DefaultAuditAttributeSanitizer() {
        this(DEFAULT_SENSITIVE_KEYWORDS, DEFAULT_MASK_VALUE);
    }

    /**
     * 使用自定义包含匹配关键字和占位值创建脱敏器，精确匹配关键字使用默认值。
     */
    public DefaultAuditAttributeSanitizer(Collection<String> sensitiveKeywords, String maskValue) {
        this(sensitiveKeywords, DEFAULT_EXACT_SENSITIVE_KEYS, maskValue);
    }

    /**
     * 使用完整参数创建脱敏器。
     *
     * @param sensitiveKeywords 包含匹配关键字
     * @param exactSensitiveKeys 精确匹配属性名
     * @param maskValue 脱敏占位值
     */
    public DefaultAuditAttributeSanitizer(
            Collection<String> sensitiveKeywords,
            Collection<String> exactSensitiveKeys,
            String maskValue) {
        this(sensitiveKeywords, exactSensitiveKeys, DEFAULT_PERSONAL_IDENTIFIER_KEYWORDS, maskValue);
    }

    /**
     * 使用完整参数创建脱敏器，并指定部分打码的个人标识属性名关键字。
     *
     * @param sensitiveKeywords 包含匹配关键字，命中后整体打码
     * @param exactSensitiveKeys 精确匹配属性名，命中后整体打码
     * @param personalIdentifierKeywords 个人标识属性名关键字，命中后保留前 3 位和后 4 位；传空集合关闭
     * @param maskValue 脱敏占位值
     * @since 4.4.0
     */
    public DefaultAuditAttributeSanitizer(
            Collection<String> sensitiveKeywords,
            Collection<String> exactSensitiveKeys,
            Collection<String> personalIdentifierKeywords,
            String maskValue) {
        this.sensitiveKeywords = normalizeKeywords(sensitiveKeywords);
        this.exactSensitiveKeys = Set.copyOf(normalizeKeywords(exactSensitiveKeys));
        this.personalIdentifierKeywords = normalizeKeywords(personalIdentifierKeywords);
        this.maskValue = maskValue == null || maskValue.isBlank() ? DEFAULT_MASK_VALUE : maskValue;
    }

    /**
     * 打码文本中连续 7 位以上的数字（手机号、证件号、卡号），保留前 3 位和后 4 位。
     *
     * <p>用于不经过属性脱敏的自由文本，例如审计事件的 {@code reason}。</p>
     *
     * @param text 原始文本，可为 {@code null}
     * @return 打码后的文本
     * @since 4.4.0
     */
    public static String maskLongDigitRuns(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return LONG_DIGIT_RUN.matcher(text).replaceAll(match -> maskMiddle(match.group()));
    }

    private static String maskMiddle(String value) {
        if (value.length() <= 7) {
            return "*".repeat(value.length());
        }
        return value.substring(0, 3) + "*".repeat(value.length() - 7) + value.substring(value.length() - 4);
    }

    /**
     * 对属性值进行脱敏并保持原有插入顺序，便于审计排查时阅读 JSON。
     */
    @Override
    public Map<String, String> sanitize(Map<String, String> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return Map.of();
        }
        Map<String, String> sanitized = new LinkedHashMap<>();
        attributes.forEach((key, value) -> {
            String trimmedKey = key == null ? "" : key.trim();
            if (trimmedKey.isBlank()) {
                return;
            }
            String text = Objects.toString(value, "");
            if (isSensitiveKey(trimmedKey) || isSensitiveValue(text)) {
                sanitized.put(trimmedKey, maskValue);
            } else if (isPersonalIdentifierKey(trimmedKey)) {
                sanitized.put(trimmedKey, maskMiddle(text.trim()));
            } else {
                sanitized.put(trimmedKey, JsonValueSanitizer.sanitizeIfJson(
                        text, this::isSensitiveKey, DefaultAuditAttributeSanitizer::isSensitiveValue, maskValue));
            }
        });
        return Collections.unmodifiableMap(sanitized);
    }

    private boolean isSensitiveKey(String key) {
        String normalized = normalize(key);
        return exactSensitiveKeys.contains(normalized) || sensitiveKeywords.stream().anyMatch(normalized::contains);
    }

    private boolean isPersonalIdentifierKey(String key) {
        if (personalIdentifierKeywords.isEmpty()) {
            return false;
        }
        String normalized = normalize(key);
        return personalIdentifierKeywords.stream().anyMatch(normalized::contains);
    }

    private static boolean isSensitiveValue(String value) {
        String trimmed = value.trim();
        return BEARER_OR_BASIC.matcher(trimmed).matches() || JWT.matcher(trimmed).matches();
    }

    private static String normalize(String value) {
        return value.replace("_", "").replace("-", "").replace(".", "").toLowerCase(Locale.ROOT);
    }

    private static List<String> normalizeKeywords(Collection<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>();
        for (String keyword : keywords) {
            if (keyword == null || keyword.isBlank()) {
                continue;
            }
            normalized.add(normalize(keyword.trim()));
        }
        return List.copyOf(normalized);
    }
}
