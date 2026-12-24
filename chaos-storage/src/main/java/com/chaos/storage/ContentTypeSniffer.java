package com.chaos.storage;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 按文件头魔数嗅探内容类型。
 *
 * <p>客户端声明的 {@code Content-Type} 可以随意填写：把 HTML 声明成 {@code image/png} 就能绕过只看声明值的白名单。
 * 嗅探器只识别少量特征明确的格式，用来做两件事：声明为这些格式时核对文件头是否相符；
 * 发现内容其实是浏览器会执行的类型（HTML、SVG、XML）或可执行文件时，按嗅探结果而不是声明值校验。
 * 识别不了的内容返回 {@code null}，不代表安全，只代表无法判断。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class ContentTypeSniffer {

    /**
     * 嗅探需要读取的文件头字节数。
     */
    public static final int PROBE_BYTES = 512;

    /**
     * Windows 可执行文件（PE）的嗅探结果。
     */
    public static final String WINDOWS_EXECUTABLE = "application/x-msdownload";

    /**
     * ELF 可执行文件的嗅探结果。
     */
    public static final String ELF_EXECUTABLE = "application/x-elf";

    private static final String ZIP = "application/zip";

    private static final String XML = "application/xml";

    private static final String SVG = "image/svg+xml";

    private static final String HTML = "text/html";

    /**
     * 声明为这些类型时，文件头必须是对应的嗅探结果。
     */
    private static final Map<String, String> SIGNED_TYPES = Map.ofEntries(
            Map.entry("image/png", "image/png"),
            Map.entry("image/jpeg", "image/jpeg"),
            Map.entry("image/jpg", "image/jpeg"),
            Map.entry("image/pjpeg", "image/jpeg"),
            Map.entry("image/gif", "image/gif"),
            Map.entry("image/webp", "image/webp"),
            Map.entry("application/pdf", "application/pdf"),
            Map.entry("application/gzip", "application/gzip"),
            Map.entry("application/x-gzip", "application/gzip"),
            Map.entry(ZIP, ZIP),
            Map.entry("application/x-zip-compressed", ZIP),
            Map.entry("application/java-archive", ZIP),
            Map.entry("application/epub+zip", ZIP));

    private static final Set<String> HTML_PREFIXES = Set.of(
            "<!doctype html", "<html", "<head", "<body", "<script", "<iframe", "<img", "<a ", "<div", "<p>",
            "<table", "<title", "<style", "<b>", "<br", "<h1", "<font");

    private ContentTypeSniffer() {
    }

    /**
     * 嗅探文件头。
     *
     * @param head 文件开头的字节
     * @param length {@code head} 中有效的字节数
     * @return 识别出的内容类型（小写）；无法识别时返回 {@code null}
     */
    public static String sniff(byte[] head, int length) {
        if (head == null || length <= 0) {
            return null;
        }
        int len = Math.min(length, head.length);
        if (startsWith(head, len, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (startsWith(head, len, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (startsWith(head, len, 'G', 'I', 'F', '8', '7', 'a') || startsWith(head, len, 'G', 'I', 'F', '8', '9', 'a')) {
            return "image/gif";
        }
        if (len >= 12 && startsWith(head, len, 'R', 'I', 'F', 'F')
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
            return "image/webp";
        }
        if (startsWith(head, len, '%', 'P', 'D', 'F', '-')) {
            return "application/pdf";
        }
        if (startsWith(head, len, 'P', 'K', 0x03, 0x04) || startsWith(head, len, 'P', 'K', 0x05, 0x06)) {
            return ZIP;
        }
        if (startsWith(head, len, 0x1F, 0x8B)) {
            return "application/gzip";
        }
        if (startsWith(head, len, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
            return "application/x-ole-storage";
        }
        if (startsWith(head, len, 0x7F, 'E', 'L', 'F')) {
            return ELF_EXECUTABLE;
        }
        if (startsWith(head, len, 'M', 'Z') && containsNul(head, Math.min(len, 64))) {
            return WINDOWS_EXECUTABLE;
        }
        return sniffMarkup(head, len);
    }

    /**
     * 声明的内容类型与嗅探结果是否相符。
     *
     * <p>只对文件头特征明确的格式（PNG、JPEG、GIF、WebP、PDF、GZIP、ZIP 及基于 ZIP 的 Office / OpenDocument 文档）
     * 做强校验；声明为其他类型时无法核对，返回 {@code true}。</p>
     *
     * @param declaredContentType 声明的内容类型，可带参数，可为空
     * @param sniffed {@link #sniff(byte[], int)} 的结果，可为 {@code null}
     * @return 相符或无法核对时返回 {@code true}
     */
    public static boolean matchesDeclared(String declaredContentType, String sniffed) {
        String expected = expectedSignature(normalize(declaredContentType));
        return expected == null || expected.equals(sniffed);
    }

    /**
     * 嗅探结果是否为必须按嗅探值校验的危险类型：浏览器会执行脚本的标记语言，或可执行文件。
     *
     * @param sniffed 嗅探结果，可为 {@code null}
     * @return 危险类型返回 {@code true}
     */
    public static boolean isDangerous(String sniffed) {
        return HTML.equals(sniffed) || SVG.equals(sniffed) || XML.equals(sniffed) || isExecutable(sniffed);
    }

    /**
     * 嗅探结果是否为可执行文件。
     *
     * @param sniffed 嗅探结果，可为 {@code null}
     * @return 可执行文件返回 {@code true}
     */
    public static boolean isExecutable(String sniffed) {
        return WINDOWS_EXECUTABLE.equals(sniffed) || ELF_EXECUTABLE.equals(sniffed);
    }

    /**
     * 声明类型与嗅探出的标记语言类型是否属于同一种（声明 {@code text/xml}、{@code application/rss+xml} 而内容是 XML 等）。
     *
     * @param declaredContentType 声明的内容类型
     * @param sniffed 嗅探结果
     * @return 属于同一种返回 {@code true}
     */
    public static boolean sameMarkup(String declaredContentType, String sniffed) {
        String declared = normalize(declaredContentType);
        if (declared.isEmpty() || sniffed == null) {
            return false;
        }
        if (declared.equals(sniffed)) {
            return true;
        }
        if (XML.equals(sniffed)) {
            return declared.equals("text/xml") || (declared.endsWith("+xml") && !declared.equals(SVG));
        }
        return false;
    }

    /**
     * 去掉参数并转小写，例如 {@code Text/Plain; charset=utf-8} → {@code text/plain}。
     *
     * @param contentType 内容类型，可为空
     * @return 规范化结果，为空时返回空串
     */
    public static String normalize(String contentType) {
        return contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    private static String expectedSignature(String declared) {
        String expected = SIGNED_TYPES.get(declared);
        if (expected != null) {
            return expected;
        }
        if (declared.startsWith("application/vnd.openxmlformats-officedocument.")
                || declared.startsWith("application/vnd.oasis.opendocument.")) {
            return ZIP;
        }
        return null;
    }

    private static String sniffMarkup(byte[] head, int len) {
        String text = new String(head, 0, len, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        int start = 0;
        if (text.startsWith("\u00ef\u00bb\u00bf")) {
            start = 3;
        }
        boolean xmlDeclared = false;
        while (true) {
            while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
                start++;
            }
            if (text.startsWith("<?xml", start)) {
                xmlDeclared = true;
                int end = text.indexOf("?>", start);
                if (end < 0) {
                    return XML;
                }
                start = end + 2;
            } else if (text.startsWith("<!--", start)) {
                int end = text.indexOf("-->", start);
                if (end < 0) {
                    break;
                }
                start = end + 3;
            } else {
                break;
            }
        }
        String rest = text.substring(Math.min(start, text.length()));
        if (rest.startsWith("<svg") || rest.startsWith("<!doctype svg")) {
            return SVG;
        }
        for (String prefix : HTML_PREFIXES) {
            if (rest.startsWith(prefix)) {
                return HTML;
            }
        }
        return xmlDeclared ? XML : null;
    }

    private static boolean startsWith(byte[] head, int len, int... signature) {
        if (len < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((head[i] & 0xFF) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsNul(byte[] head, int len) {
        for (int i = 0; i < len; i++) {
            if (head[i] == 0) {
                return true;
            }
        }
        return false;
    }
}
