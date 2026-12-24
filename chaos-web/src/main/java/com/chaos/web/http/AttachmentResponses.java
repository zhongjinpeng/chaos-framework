package com.chaos.web.http;

import java.util.Locale;
import java.util.Set;
import com.chaos.core.file.AttachmentFile;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * HTTP 附件下载响应构造工具，统一 UTF-8 文件名编码和内容元数据。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class AttachmentResponses {

    private static final String NOSNIFF_HEADER = "X-Content-Type-Options";

    private AttachmentResponses() {
    }

    /** 构造附件形式的 {@code Content-Disposition} 响应头。 */
    public static String contentDisposition(String fileName) {
        return ContentDisposition.attachment()
                .filename(
                        Objects.requireNonNull(fileName, "fileName must not be null"),
                        StandardCharsets.UTF_8)
                .build()
                .toString();
    }

    /**
     * 将应用层附件契约包装为附件下载响应。
     *
     * @param file 附件文件，不能为空
     * @return 带 UTF-8 文件名的附件响应
     */
    public static ResponseEntity<byte[]> of(AttachmentFile file) {
        Objects.requireNonNull(file, "file must not be null");
        return of(file.name(), file.contentType(), file.content());
    }

    /**
     * 可以安全地在浏览器里内嵌展示的内容类型：位图、PDF、纯文本和常见音视频。
     *
     * <p>HTML、SVG、XML 等能执行脚本的类型不在其中：以站点自己的源内嵌展示用户上传的这类文件就是存储型 XSS。</p>
     *
     * @since 4.4.0
     */
    public static final Set<String> SAFE_INLINE_TYPES = Set.of(
            "image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp", "image/avif",
            "application/pdf", "text/plain",
            "audio/mpeg", "audio/ogg", "audio/wav", "video/mp4", "video/webm");

    /**
     * 将应用层附件契约包装为浏览器内嵌展示响应。
     *
     * <p>只有 {@link #SAFE_INLINE_TYPES} 中的类型才内嵌展示；其余类型（HTML、SVG、XML、未知类型等）自动降级为
     * 附件下载。响应始终带 {@code X-Content-Type-Options: nosniff}，阻止浏览器把声明为图片的内容嗅探成 HTML 执行。</p>
     *
     * @param file 附件文件，不能为空
     * @return 带内嵌文件名的响应；类型不安全时为附件下载响应
     */
    public static ResponseEntity<byte[]> inline(AttachmentFile file) {
        Objects.requireNonNull(file, "file must not be null");
        byte[] content = file.content();
        MediaType mediaType = MediaType.parseMediaType(file.contentType());
        boolean safe = SAFE_INLINE_TYPES.contains(
                (mediaType.getType() + "/" + mediaType.getSubtype()).toLowerCase(Locale.ROOT));
        ContentDisposition disposition = (safe ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(file.name(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(NOSNIFF_HEADER, "nosniff")
                .contentType(safe ? mediaType : MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(content.length)
                .body(content);
    }

    /** 将内存中的文件内容包装为附件下载响应。 */
    public static ResponseEntity<byte[]> of(String fileName, String contentType, byte[] content) {
        byte[] body = Objects.requireNonNull(content, "content must not be null");
        MediaType mediaType = MediaType.parseMediaType(
                Objects.requireNonNull(contentType, "contentType must not be null"));
        return ResponseEntity.ok()
                .contentType(mediaType)
                .contentLength(body.length)
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(fileName))
                .body(body);
    }

    /** 将文件内容生产过程交给 Servlet 容器分块写入附件响应。 */
    public static ResponseEntity<StreamingResponseBody> streaming(
            String fileName, String contentType, StreamingResponseBody body) {
        MediaType mediaType = MediaType.parseMediaType(
                Objects.requireNonNull(contentType, "contentType must not be null"));
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(fileName))
                .body(Objects.requireNonNull(body, "body must not be null"));
    }

}
