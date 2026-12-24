package com.chaos.storage;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 上传策略。
 *
 * @param maxObjectSize 单个对象最大字节数，{@code <= 0} 表示不限制
 * @param allowedContentTypes 允许的 contentType（小写，支持 {@code image/*} 通配），为空表示不限制普通类型；
 *                            浏览器会执行脚本的类型（HTML、XML 与所有 {@code *+xml}、JavaScript）无论是否为空都只能显式列出才放行；
 *                            contentType 为空时按对象 key 的扩展名推断（见 {@link #allowsUpload(String, String)}）
 * @param sniffContentType 是否按文件头魔数核对内容类型（见 {@link #allowsContent(String, String, byte[], int)}）
 * @param allowPresignedPut 是否允许签发预签名 PUT 直传地址；直传绕过应用服务，大小和内容都无法在上传时校验
 * @author Michael
 * @since 1.0.0
 */
public record StoragePolicy(long maxObjectSize, Set<String> allowedContentTypes, boolean sniffContentType,
        boolean allowPresignedPut) {

    /**
     * 规范化策略。
     */
    public StoragePolicy {
        allowedContentTypes = allowedContentTypes == null
                ? Set.of()
                : allowedContentTypes.stream()
                        .filter(type -> type != null && !type.isBlank())
                        .map(type -> type.trim().toLowerCase(Locale.ROOT))
                        .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 创建只限制大小和声明类型的策略：开启魔数嗅探，不允许预签名 PUT 直传。
     *
     * @param maxObjectSize 单个对象最大字节数，{@code <= 0} 表示不限制
     * @param allowedContentTypes 允许的 contentType
     */
    public StoragePolicy(long maxObjectSize, Set<String> allowedContentTypes) {
        this(maxObjectSize, allowedContentTypes, true, false);
    }

    /**
     * 不做限制的策略：不限大小和类型，不嗅探，允许预签名 PUT 直传。
     */
    public static StoragePolicy unrestricted() {
        return new StoragePolicy(0, Set.of(), false, true);
    }

    /**
     * 结合文件头判断一次上传是否允许：先按声明值校验（{@link #allowsUpload(String, String)}），
     * 开启嗅探时再核对文件头。
     *
     * <ul>
     *     <li>声明为文件头特征明确的格式（PNG、JPEG、GIF、WebP、PDF、GZIP、ZIP 及基于 ZIP 的文档）而文件头不符：拒绝；</li>
     *     <li>内容其实是 HTML、SVG、XML：按嗅探出的类型再走一遍白名单，这些类型只有显式列出才放行；</li>
     *     <li>内容是可执行文件（PE、ELF）：只有白名单显式列出嗅探类型才放行。</li>
     * </ul>
     *
     * @param contentType 声明的 contentType，可为空
     * @param objectKey 对象 key，可为空
     * @param head 文件开头的字节（建议 {@link ContentTypeSniffer#PROBE_BYTES} 字节）
     * @param length {@code head} 中有效的字节数
     * @return 允许上传时返回 {@code true}
     * @since 4.4.0
     */
    public boolean allowsContent(String contentType, String objectKey, byte[] head, int length) {
        if (!allowsUpload(contentType, objectKey)) {
            return false;
        }
        if (!sniffContentType) {
            return true;
        }
        String sniffed = ContentTypeSniffer.sniff(head, length);
        if (!ContentTypeSniffer.matchesDeclared(contentType, sniffed)) {
            return false;
        }
        if (!ContentTypeSniffer.isDangerous(sniffed)) {
            return true;
        }
        if (ContentTypeSniffer.isExecutable(sniffed)) {
            return allowedContentTypes.contains(sniffed);
        }
        // 声明值与嗅探出的标记语言一致时，声明值已经通过了上面的白名单校验。
        return ContentTypeSniffer.sameMarkup(contentType, sniffed) || allowedContentTypes.contains(sniffed);
    }

    /**
     * 是否限制对象大小。
     */
    public boolean limitsSize() {
        return maxObjectSize > 0;
    }

    /**
     * 判断 contentType 是否允许。忽略参数部分，例如 {@code text/plain; charset=utf-8}。
     */
    public boolean allowsContentType(String contentType) {
        String type = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (allowedContentTypes.isEmpty()) {
            // 未配置白名单时同样拒绝可执行脚本的类型：经 MinIO/OSS 预签名地址直出时会形成存储型 XSS。
            return !isActiveContentType(type);
        }
        if (type.isEmpty()) {
            return false;
        }
        if (allowedContentTypes.contains(type)) {
            return true;
        }
        if (isActiveContentType(type)) {
            // 可执行脚本的类型（SVG、HTML 等）只有显式列出时才允许，通配符 image/* 不放行：
            // 这些文件经 MinIO/OSS 预签名地址同源直出时会形成存储型 XSS。
            return false;
        }
        int slash = type.indexOf('/');
        return slash > 0 && allowedContentTypes.contains(type.substring(0, slash) + "/*");
    }

    /**
     * 判断一次上传是否允许：contentType 为空时按对象 key 的扩展名推断。
     *
     * <p>OSS 等存储在上传未给出 Content-Type 时会按 key 扩展名推断（{@code a.html} 被存为 {@code text/html}），
     * 因此 contentType 为空、扩展名对应可执行脚本的类型时，按推断出的类型校验。</p>
     *
     * @param contentType 声明的 contentType，可为空
     * @param objectKey 对象 key，可为空
     * @return 允许上传时返回 {@code true}
     * @since 3.0.0
     */
    public boolean allowsUpload(String contentType, String objectKey) {
        if ((contentType == null || contentType.isBlank()) && objectKey != null) {
            int dot = objectKey.lastIndexOf('.');
            String inferred = dot < 0 || objectKey.indexOf('/', dot) >= 0 ? null
                    : ACTIVE_EXTENSIONS.get(objectKey.substring(dot + 1).trim().toLowerCase(Locale.ROOT));
            if (inferred != null) {
                return allowsContentType(inferred);
            }
        }
        return allowsContentType(contentType);
    }

    private static boolean isActiveContentType(String type) {
        // 所有 *+xml（SVG、XHTML、RSS、Atom、XSLT 等）都可能按 XML 渲染并执行 XHTML 命名空间里的脚本。
        return ACTIVE_CONTENT_TYPES.contains(type) || type.endsWith("+xml");
    }

    /**
     * 浏览器会执行其中脚本的内容类型（另加所有 {@code *+xml}）；只能通过显式白名单放行，不受通配符影响。
     */
    private static final Set<String> ACTIVE_CONTENT_TYPES = Set.of(
            "text/html", "text/xml", "application/xml", "text/xsl", "text/javascript", "application/javascript",
            "application/x-javascript", "application/ecmascript", "text/ecmascript");

    /**
     * 可执行脚本类型的常见扩展名，用于 contentType 为空时推断。
     */
    private static final Map<String, String> ACTIVE_EXTENSIONS = Map.ofEntries(
            Map.entry("html", "text/html"), Map.entry("htm", "text/html"), Map.entry("shtml", "text/html"),
            Map.entry("xhtml", "application/xhtml+xml"), Map.entry("xht", "application/xhtml+xml"),
            Map.entry("svg", "image/svg+xml"), Map.entry("svgz", "image/svg+xml"),
            Map.entry("xml", "application/xml"), Map.entry("xsl", "text/xsl"), Map.entry("xslt", "text/xsl"),
            Map.entry("js", "text/javascript"), Map.entry("mjs", "text/javascript"),
            Map.entry("rss", "application/rss+xml"), Map.entry("atom", "application/atom+xml"));
}
