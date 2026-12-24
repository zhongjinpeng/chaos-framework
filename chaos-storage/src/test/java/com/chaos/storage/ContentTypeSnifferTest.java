package com.chaos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 魔数嗅探与基于嗅探的上传策略测试。
 */
class ContentTypeSnifferTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};

    private static final byte[] ZIP = {'P', 'K', 0x03, 0x04, 0x14, 0};

    private static final byte[] PE = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0};

    /**
     * 常见二进制格式按文件头识别，识别不了的返回 null。
     */
    @Test
    void shouldSniffBinarySignatures() {
        assertThat(sniff(PNG)).isEqualTo("image/png");
        assertThat(sniff(JPEG)).isEqualTo("image/jpeg");
        assertThat(sniff(bytes("GIF89a..."))).isEqualTo("image/gif");
        assertThat(sniff(bytes("RIFF\0\0\0\0WEBPVP8 "))).isEqualTo("image/webp");
        assertThat(sniff(bytes("%PDF-1.7"))).isEqualTo("application/pdf");
        assertThat(sniff(ZIP)).isEqualTo("application/zip");
        assertThat(sniff(new byte[] {0x1F, (byte) 0x8B, 8})).isEqualTo("application/gzip");
        assertThat(sniff(new byte[] {0x7F, 'E', 'L', 'F', 2})).isEqualTo(ContentTypeSniffer.ELF_EXECUTABLE);
        assertThat(sniff(PE)).isEqualTo(ContentTypeSniffer.WINDOWS_EXECUTABLE);
        assertThat(sniff(bytes("MZ is how this note begins"))).isNull();
        assertThat(sniff(bytes("plain text, a,b,c"))).isNull();
        assertThat(sniff(new byte[0])).isNull();
        assertThat(ContentTypeSniffer.sniff(null, 0)).isNull();
    }

    /**
     * 标记语言忽略 BOM、前导空白、XML 声明和注释后识别，大小写不敏感。
     */
    @Test
    void shouldSniffMarkupBehindBomWhitespaceDeclarationAndComments() {
        assertThat(sniff(bytes("\n  <!DOCTYPE HTML><html>"))).isEqualTo("text/html");
        assertThat(sniff(bytes("<ScRiPt>alert(1)</script>"))).isEqualTo("text/html");
        assertThat(sniff(bytes("<!-- c --><html>"))).isEqualTo("text/html");
        assertThat(sniff(bytes("<svg xmlns=\"http://www.w3.org/2000/svg\">"))).isEqualTo("image/svg+xml");
        assertThat(sniff(bytes("<?xml version=\"1.0\"?>\n<!-- c -->\n<svg>"))).isEqualTo("image/svg+xml");
        assertThat(sniff(bytes("<?xml version=\"1.0\"?><root/>"))).isEqualTo("application/xml");
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, '<', 'h', 't', 'm', 'l', '>'};
        assertThat(sniff(bom)).isEqualTo("text/html");
        assertThat(sniff(bytes("a < b and <html> later"))).isNull();
    }

    /**
     * 声明为特征明确的格式时文件头必须相符；声明为其他类型时无法核对。
     */
    @Test
    void shouldCompareDeclaredTypeWithSignature() {
        assertThat(ContentTypeSniffer.matchesDeclared("image/png", "image/png")).isTrue();
        assertThat(ContentTypeSniffer.matchesDeclared("IMAGE/JPG; q=1", "image/jpeg")).isTrue();
        assertThat(ContentTypeSniffer.matchesDeclared("image/png", "text/html")).isFalse();
        assertThat(ContentTypeSniffer.matchesDeclared("image/png", null)).isFalse();
        assertThat(ContentTypeSniffer.matchesDeclared(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/zip")).isTrue();
        assertThat(ContentTypeSniffer.matchesDeclared(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/pdf")).isFalse();
        assertThat(ContentTypeSniffer.matchesDeclared("text/csv", null)).isTrue();
        assertThat(ContentTypeSniffer.matchesDeclared("application/octet-stream", "image/png")).isTrue();
        assertThat(ContentTypeSniffer.matchesDeclared(null, "image/png")).isTrue();
    }

    /**
     * 回归：只看声明值时，把 HTML / SVG 声明成图片或二进制流即可绕过白名单。
     */
    @Test
    void policyShouldRejectDisguisedActiveContent() {
        StoragePolicy policy = new StoragePolicy(0, Set.of("image/*", "application/octet-stream", "text/plain"));
        byte[] html = bytes("<html><script>alert(1)</script>");
        byte[] svg = bytes("<svg onload=alert(1)>");

        assertThat(policy.allowsContent("image/png", "a.png", PNG, PNG.length)).isTrue();
        assertThat(policy.allowsContent("image/png", "a.png", html, html.length)).isFalse();
        assertThat(policy.allowsContent("image/png", "a.png", JPEG, JPEG.length)).isFalse();
        assertThat(policy.allowsContent("application/octet-stream", "a.bin", html, html.length)).isFalse();
        assertThat(policy.allowsContent("text/plain", "a.txt", svg, svg.length)).isFalse();
        assertThat(policy.allowsContent("application/octet-stream", "a.bin", PE, PE.length)).isFalse();
        assertThat(policy.allowsContent("application/octet-stream", "a.bin", PNG, PNG.length)).isTrue();
        assertThat(policy.allowsContent("text/plain", "a.txt", bytes("hello"), 5)).isTrue();
        assertThat(policy.allowsContent("text/html", "a.html", html, html.length)).isFalse();
    }

    /**
     * 显式列出的活动类型仍可上传（声明值或嗅探值命中白名单），关闭嗅探后只看声明值。
     */
    @Test
    void policyShouldHonourExplicitAllowListAndSniffSwitch() {
        byte[] svg = bytes("<?xml version=\"1.0\"?><svg>");
        byte[] xml = bytes("<?xml version=\"1.0\"?><feed/>");
        StoragePolicy explicit = new StoragePolicy(0,
                Set.of("image/svg+xml", "application/atom+xml", ContentTypeSniffer.WINDOWS_EXECUTABLE));

        assertThat(explicit.allowsContent("image/svg+xml", "a.svg", svg, svg.length)).isTrue();
        assertThat(explicit.allowsContent("application/atom+xml", "a.atom", xml, xml.length)).isTrue();
        assertThat(explicit.allowsContent("application/atom+xml", "a.atom", svg, svg.length)).isTrue();
        assertThat(explicit.allowsContent(ContentTypeSniffer.WINDOWS_EXECUTABLE, "a.exe", PE, PE.length)).isTrue();

        StoragePolicy unchecked = new StoragePolicy(0, Set.of("image/*"), false, false);
        byte[] html = bytes("<html>");
        assertThat(unchecked.allowsContent("image/png", "a.png", html, html.length)).isTrue();
        assertThat(StoragePolicy.unrestricted().sniffContentType()).isFalse();
        assertThat(StoragePolicy.unrestricted().allowPresignedPut()).isTrue();
        assertThat(new StoragePolicy(1, Set.of()).sniffContentType()).isTrue();
        assertThat(new StoragePolicy(1, Set.of()).allowPresignedPut()).isFalse();
    }

    private static String sniff(byte[] head) {
        return ContentTypeSniffer.sniff(head, head.length);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }
}
