package com.chaos.ai;

import java.net.URI;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 多模态消息中的单个内容片段。当前仅用于用户消息，支持文本、Base64 编码图片与 HTTPS 图片地址。
 *
 * @author Michael
 * @since 4.4.0
 */
public sealed interface ContentPart permits ContentPart.TextPart, ContentPart.ImageDataPart, ContentPart.ImageUrlPart {

    /**
     * 是否为非文本的媒体片段。
     */
    default boolean isMedia() {
        return !(this instanceof TextPart);
    }

    /**
     * 创建文本片段。
     */
    static TextPart text(String text) {
        return new TextPart(text);
    }

    /**
     * 创建 Base64 编码的图片片段（不含 {@code data:...;base64,} 前缀）。
     */
    static ImageDataPart imageData(String mediaType, String base64Data) {
        return new ImageDataPart(mediaType, base64Data);
    }

    /**
     * 由原始图片字节创建图片片段。
     */
    static ImageDataPart imageData(String mediaType, byte[] bytes) {
        Objects.requireNonNull(bytes, "image bytes");
        if (bytes.length == 0) {
            throw new IllegalArgumentException("image bytes must not be empty");
        }
        if (bytes.length > ImageDataPart.MAX_BYTES) {
            throw new IllegalArgumentException("image exceeds maximum size of " + ImageDataPart.MAX_BYTES + " bytes");
        }
        return new ImageDataPart(mediaType, Base64.getEncoder().encodeToString(bytes));
    }

    /**
     * 创建 HTTPS 图片地址片段。
     */
    static ImageUrlPart imageUrl(String url) {
        return new ImageUrlPart(url, null);
    }

    /**
     * 创建带清晰度提示的 HTTPS 图片地址片段。
     */
    static ImageUrlPart imageUrl(String url, String detail) {
        return new ImageUrlPart(url, detail);
    }

    /**
     * 文本片段。
     *
     * @param text 文本内容，不能为空白
     */
    record TextPart(String text) implements ContentPart {

        public TextPart {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("text part must not be blank");
            }
        }
    }

    /**
     * 内联 Base64 图片片段。
     *
     * @param mediaType  图片 MIME 类型，仅允许 {@link #SUPPORTED_MEDIA_TYPES}
     * @param base64Data 标准 Base64 编码数据（不含 {@code data:...;base64,} 前缀），解码后不超过 {@value #MAX_BYTES} 字节
     */
    record ImageDataPart(String mediaType, String base64Data) implements ContentPart {

        /** 允许的图片 MIME 类型。 */
        public static final Set<String> SUPPORTED_MEDIA_TYPES =
                Set.of("image/png", "image/jpeg", "image/webp", "image/gif");

        /** 单张内联图片解码后的最大字节数（10 MiB）。 */
        public static final int MAX_BYTES = 10 * 1024 * 1024;

        private static final int MAX_BASE64_LENGTH = ((MAX_BYTES + 2) / 3) * 4;

        public ImageDataPart {
            if (mediaType == null || mediaType.isBlank()) {
                throw new IllegalArgumentException("image mediaType must not be blank");
            }
            mediaType = mediaType.strip().toLowerCase(Locale.ROOT);
            if (!SUPPORTED_MEDIA_TYPES.contains(mediaType)) {
                throw new IllegalArgumentException("unsupported image mediaType: " + mediaType);
            }
            if (base64Data == null || base64Data.isBlank()) {
                throw new IllegalArgumentException("image base64Data must not be blank");
            }
            if (base64Data.startsWith("data:")) {
                throw new IllegalArgumentException("image base64Data must not include data URI prefix");
            }
            validateBase64(base64Data);
        }

        /**
         * 转为 {@code data:<mediaType>;base64,<data>} 格式，供 OpenAI 兼容接口使用。
         */
        public String toDataUri() {
            return "data:" + mediaType + ";base64," + base64Data;
        }

        @Override
        public String toString() {
            return "ImageDataPart[mediaType=" + mediaType + ", base64Length=" + base64Data.length() + "]";
        }

        private static void validateBase64(String data) {
            int length = data.length();
            if (length > MAX_BASE64_LENGTH) {
                throw new IllegalArgumentException("image exceeds maximum size of " + MAX_BYTES + " bytes");
            }
            if (length % 4 != 0) {
                throw new IllegalArgumentException("image base64Data is not valid Base64");
            }
            int padding = 0;
            for (int i = 0; i < length; i++) {
                char c = data.charAt(i);
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '+' || c == '/') {
                    if (padding > 0) {
                        throw new IllegalArgumentException("image base64Data is not valid Base64");
                    }
                } else if (c == '=') {
                    padding++;
                    if (padding > 2) {
                        throw new IllegalArgumentException("image base64Data is not valid Base64");
                    }
                } else {
                    throw new IllegalArgumentException("image base64Data is not valid Base64");
                }
            }
            int decodedBytes = (length / 4) * 3 - padding;
            if (decodedBytes <= 0) {
                throw new IllegalArgumentException("image base64Data must not be empty");
            }
            if (decodedBytes > MAX_BYTES) {
                throw new IllegalArgumentException("image exceeds maximum size of " + MAX_BYTES + " bytes");
            }
        }
    }

    /**
     * 远程图片地址片段，仅允许 {@code https://} 协议以防 SSRF 或本地文件读取。
     *
     * @param url    HTTPS 图片地址
     * @param detail 清晰度提示（{@code auto}、{@code low}、{@code high}），可为 {@code null}；
     *               OpenAI 兼容接口会透传该字段，Anthropic 接口忽略它
     */
    record ImageUrlPart(String url, String detail) implements ContentPart {

        /** 允许的清晰度取值。 */
        public static final Set<String> SUPPORTED_DETAILS = Set.of("auto", "low", "high");

        public ImageUrlPart {
            if (url == null || url.isBlank()) {
                throw new IllegalArgumentException("image url must not be blank");
            }
            url = url.strip();
            URI uri;
            try {
                uri = URI.create(url);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("invalid image url: " + url, e);
            }
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()) {
                throw new IllegalArgumentException("image url must use https with a host: " + url);
            }
            if (detail != null) {
                detail = detail.strip().toLowerCase(Locale.ROOT);
                if (detail.isEmpty()) {
                    detail = null;
                } else if (!SUPPORTED_DETAILS.contains(detail)) {
                    throw new IllegalArgumentException("unsupported image detail: " + detail);
                }
            }
        }

        /**
         * 不指定清晰度提示的图片地址片段。
         */
        public ImageUrlPart(String url) {
            this(url, null);
        }
    }
}
