package com.chaos.core.xss;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Servlet 与 WebFlux 共用的输入端 XSS 处理规则。
 *
 * <p>两种策略：</p>
 * <ul>
 *     <li>{@link #escape(String)}：对 {@code & < > " '} 做 HTML 实体转义，与 Servlet {@code XssRequestWrapper} 一致；</li>
 *     <li>{@link #containsMarkup(String)}：检测 HTML 标签起始、{@code on*=} 事件属性、{@code javascript:}/{@code vbscript:}
 *     及 {@code data:text/html} 伪协议，先解码数字/命名字符实体并去除空白与控制字符，避免大小写、空白、实体编码等简单绕过。</li>
 * </ul>
 *
 * <p>输入端过滤只是纵深防御，不能替代输出端按上下文编码。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class XssSanitizer {

    /**
     * 承载协议语义或认证凭据的请求头（小写），转义会破坏其含义，应保持原值。
     */
    public static final Set<String> RAW_HEADERS = Set.of(
            "authorization", "cookie", "content-type", "accept", "accept-language", "accept-encoding",
            "host", "idempotency-key", "x-request-id", "x-trace-id", "x-span-id",
            "x-app-key", "x-timestamp", "x-nonce", "x-signature",
            "traceparent", "tracestate", "baggage",
            "if-none-match", "if-match", "if-modified-since", "if-unmodified-since",
            "origin", "referer", "user-agent"
    );

    /**
     * 浏览器会解析成标签的片段：{@code <标签名} 后紧跟空白、{@code /} 或 {@code >}，闭合标签 {@code </名>}，
     * 以及 {@code <!}、{@code <?}。{@code a<b}、{@code x</y} 这类比较或搜索表达式不算标签，不会被拒绝；
     * {@code <img src=x onerror=...>} 这类不完整写法仍会被事件属性规则拦下。
     */
    private static final Pattern TAG_OPEN =
            Pattern.compile("<(?:[a-z][a-z0-9-]*(?=[\\s/>])|/[a-z][a-z0-9-]*\\s*>|[!?])");

    private static final Pattern EVENT_HANDLER = Pattern.compile("(?:^|[^a-z0-9_])on[a-z]+\\s*=");

    private static final Pattern DANGEROUS_SCHEME = Pattern.compile("(?:javascript|vbscript|livescript):|data:text/html");

    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(x[0-9a-f]+|[0-9]+);?");

    private static final Pattern INVISIBLE = Pattern.compile("[\\s\\x00-\\x1f\\x7f\\u200b-\\u200d\\ufeff]+");

    private XssSanitizer() {
    }

    /**
     * 对常见 HTML 危险字符做实体转义；{@code null} 或空白原样返回。
     *
     * @param value 原始值
     * @return 转义后的值
     */
    public static String escape(String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#x27;");
    }

    /**
     * 判断请求头是否应保持原值。
     *
     * @param name 请求头名
     * @return 属于 {@link #RAW_HEADERS} 时返回 {@code true}
     */
    public static boolean isRawHeader(String name) {
        return name != null && RAW_HEADERS.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * 检测值中是否含有可执行的 HTML/脚本片段。
     *
     * @param value 已完成 URL 解码的参数值
     * @return 命中危险片段时返回 {@code true}
     */
    public static boolean containsMarkup(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        String normalized = decodeEntities(value.toLowerCase(Locale.ROOT)).toLowerCase(Locale.ROOT);
        if (TAG_OPEN.matcher(normalized).find() || EVENT_HANDLER.matcher(normalized).find()) {
            return true;
        }
        String compact = INVISIBLE.matcher(normalized).replaceAll("");
        return DANGEROUS_SCHEME.matcher(compact).find();
    }

    private static String decodeEntities(String value) {
        if (value.indexOf('&') < 0) {
            return value;
        }
        Matcher matcher = NUMERIC_ENTITY.matcher(value);
        StringBuilder decoded = new StringBuilder(value.length());
        while (matcher.find()) {
            String digits = matcher.group(1);
            int codePoint;
            try {
                codePoint = digits.charAt(0) == 'x'
                        ? Integer.parseInt(digits.substring(1), 16)
                        : Integer.parseInt(digits);
            } catch (NumberFormatException ex) {
                codePoint = -1;
            }
            String replacement = Character.isValidCodePoint(codePoint)
                    ? new String(Character.toChars(codePoint))
                    : matcher.group();
            matcher.appendReplacement(decoded, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(decoded);
        return decoded.toString()
                .replace("&lt;", "<")
                .replace("&colon;", ":")
                .replace("&tab;", "\t")
                .replace("&newline;", "\n");
    }
}
