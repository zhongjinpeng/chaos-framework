package com.chaos.audit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 零外部依赖的轻量 JSON 结构递归脱敏工具。
 *
 * <p>{@code chaos-audit} 核心契约包不允许依赖基础设施框架，且 {@code jackson-databind} 为可选依赖，
 * 因此使用内置 RFC 8259 解析器对 {@code changes} 等 JSON 字符串内部的敏感属性名、凭据特征值以及
 * {@code DataChange.FieldChange}（{@code {"field":"password","before":"...","after":"..."}}）结构递归脱敏。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class JsonValueSanitizer {

    private static final Set<String> DESCRIPTOR_NAME_KEYS = Set.of("field", "fieldname", "property", "name");

    private static final Set<String> DESCRIPTOR_VALUE_KEYS = Set.of(
            "before", "after", "oldvalue", "newvalue", "value");

    /**
     * 单层 JSON 允许的最大嵌套深度。超过时整段按敏感值掩码，避免恶意输入撑爆调用栈，
     * 也避免把没有检查完的内容原样写入审计。
     */
    static final int MAX_DEPTH = 64;

    /**
     * 字符串值里再嵌套 JSON 字符串时，最多递归解析的层数。
     */
    private static final int MAX_EMBEDDED_LEVELS = 4;

    private JsonValueSanitizer() {
    }

    static String sanitizeIfJson(
            String text,
            Predicate<String> sensitiveKeyPredicate,
            Predicate<String> sensitiveValuePredicate,
            String maskValue) {
        return sanitizeIfJson(text, sensitiveKeyPredicate, sensitiveValuePredicate, maskValue, 0);
    }

    private static String sanitizeIfJson(
            String text,
            Predicate<String> sensitiveKeyPredicate,
            Predicate<String> sensitiveValuePredicate,
            String maskValue,
            int embeddedLevel) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        if (trimmed.length() < 2) {
            return text;
        }
        char first = trimmed.charAt(0);
        char last = trimmed.charAt(trimmed.length() - 1);
        if (!((first == '{' && last == '}') || (first == '[' && last == ']'))) {
            return text;
        }
        if (embeddedLevel > MAX_EMBEDDED_LEVELS) {
            return maskValue;
        }
        try {
            Parser parser = new Parser(trimmed);
            Object parsed = parser.parseValue();
            parser.skipWhitespace();
            if (!parser.eof()) {
                return text;
            }
            Object sanitized = sanitizeNode(
                    parsed, sensitiveKeyPredicate, sensitiveValuePredicate, maskValue, embeddedLevel);
            StringBuilder out = new StringBuilder(trimmed.length());
            writeJson(sanitized, out);
            return out.toString();
        } catch (TooDeepException ex) {
            return maskValue;
        } catch (IllegalArgumentException ex) {
            return text;
        }
    }

    @SuppressWarnings("unchecked")
    private static Object sanitizeNode(
            Object node,
            Predicate<String> sensitiveKeyPredicate,
            Predicate<String> sensitiveValuePredicate,
            String maskValue,
            int embeddedLevel) {
        if (node instanceof Map<?, ?> rawMap) {
            Map<String, Object> map = (Map<String, Object>) rawMap;
            boolean descriptorSensitive = isDescriptorForSensitiveField(map, sensitiveKeyPredicate);
            Map<String, Object> result = new LinkedHashMap<>(map.size());
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                String key = entry.getKey();
                Object val = entry.getValue();
                if (val == null || val == JsonNull.INSTANCE) {
                    result.put(key, JsonNull.INSTANCE);
                } else if (sensitiveKeyPredicate.test(key)
                        || (descriptorSensitive && isDescriptorValueKey(key))) {
                    result.put(key, maskValue);
                } else {
                    result.put(key, sanitizeNode(
                            val, sensitiveKeyPredicate, sensitiveValuePredicate, maskValue, embeddedLevel));
                }
            }
            return result;
        }
        if (node instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) {
                result.add(sanitizeNode(item, sensitiveKeyPredicate, sensitiveValuePredicate, maskValue, embeddedLevel));
            }
            return result;
        }
        if (node instanceof String str) {
            if (sensitiveValuePredicate.test(str)) {
                return maskValue;
            }
            return sanitizeIfJson(str, sensitiveKeyPredicate, sensitiveValuePredicate, maskValue, embeddedLevel + 1);
        }
        return node;
    }

    private static boolean isDescriptorForSensitiveField(
            Map<String, Object> map, Predicate<String> sensitiveKeyPredicate) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String normalizedKey = normalizeSimple(entry.getKey());
            if (DESCRIPTOR_NAME_KEYS.contains(normalizedKey)
                    && entry.getValue() instanceof String fieldName
                    && sensitiveKeyPredicate.test(fieldName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDescriptorValueKey(String key) {
        return DESCRIPTOR_VALUE_KEYS.contains(normalizeSimple(key));
    }

    private static String normalizeSimple(String key) {
        return key == null ? "" : key.replace("_", "").replace("-", "").toLowerCase(java.util.Locale.ROOT);
    }

    @SuppressWarnings("unchecked")
    private static void writeJson(Object value, StringBuilder out) {
        if (value == null || value == JsonNull.INSTANCE) {
            out.append("null");
            return;
        }
        if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> entry : ((Map<String, Object>) map).entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeString(entry.getKey(), out);
                out.append(':');
                writeJson(entry.getValue(), out);
            }
            out.append('}');
            return;
        }
        if (value instanceof List<?> list) {
            out.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                writeJson(list.get(i), out);
            }
            out.append(']');
            return;
        }
        if (value instanceof String str) {
            writeString(str, out);
            return;
        }
        if (value instanceof RawLiteral raw) {
            out.append(raw.text());
            return;
        }
        writeString(String.valueOf(value), out);
    }

    private static void writeString(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        out.append('"');
    }

    private enum JsonNull {
        INSTANCE
    }

    private record RawLiteral(String text) {
    }

    private static final class TooDeepException extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        TooDeepException() {
            super("JSON nesting exceeds " + MAX_DEPTH, null);
        }
    }

    private static final class Parser {

        private final String input;

        private int pos;

        private int depth;

        Parser(String input) {
            this.input = input;
        }

        boolean eof() {
            return pos >= input.length();
        }

        void skipWhitespace() {
            while (pos < input.length()) {
                char ch = input.charAt(pos);
                if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue() {
            skipWhitespace();
            if (eof()) {
                throw new IllegalArgumentException("Unexpected EOF");
            }
            char ch = input.charAt(pos);
            return switch (ch) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", new RawLiteral("true"));
                case 'f' -> parseLiteral("false", new RawLiteral("false"));
                case 'n' -> parseLiteral("null", JsonNull.INSTANCE);
                default -> {
                    if (ch == '-' || (ch >= '0' && ch <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected char: " + ch);
                }
            };
        }

        private void enter() {
            if (++depth > MAX_DEPTH) {
                throw new TooDeepException();
            }
        }

        private Map<String, Object> parseObject() {
            expect('{');
            enter();
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                depth--;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue();
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek('}')) {
                    pos++;
                    depth--;
                    return map;
                } else {
                    throw new IllegalArgumentException("Expected ',' or '}'");
                }
            }
        }

        private List<Object> parseArray() {
            expect('[');
            enter();
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                depth--;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek(']')) {
                    pos++;
                    depth--;
                    return list;
                } else {
                    throw new IllegalArgumentException("Expected ',' or ']'");
                }
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char ch = input.charAt(pos++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\') {
                    if (eof()) {
                        throw new IllegalArgumentException("Unterminated escape");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > input.length()) {
                                throw new IllegalArgumentException("Invalid unicode escape");
                            }
                            sb.append((char) Integer.parseInt(input.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Illegal escape: " + esc);
                    }
                } else {
                    sb.append(ch);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private RawLiteral parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            readDigits();
            if (peek('.')) {
                pos++;
                readDigits();
            }
            if (pos < input.length() && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                pos++;
                if (pos < input.length() && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) {
                    pos++;
                }
                readDigits();
            }
            return new RawLiteral(input.substring(start, pos));
        }

        private void readDigits() {
            int start = pos;
            while (pos < input.length() && input.charAt(pos) >= '0' && input.charAt(pos) <= '9') {
                pos++;
            }
            if (pos == start) {
                throw new IllegalArgumentException("Expected digit");
            }
        }

        private Object parseLiteral(String literal, Object value) {
            if (!input.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Invalid literal");
            }
            pos += literal.length();
            return value;
        }

        private boolean peek(char expected) {
            return pos < input.length() && input.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (eof() || input.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "'");
            }
            pos++;
        }
    }
}
