package com.chaos.autoconfigure.storage;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * 对象存储自动装配配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.storage")
public class ChaosStorageProperties {

    /**
     * 默认对象存储 provider；未设置时不自动注册 ObjectStorageClient。
     */
    private Provider provider = Provider.NONE;

    /**
     * 单个对象最大大小，例如 {@code 20MB}；为空表示不限制。大小未知的流式上传会在读取超限时中断。
     */
    private DataSize maxObjectSize;

    /**
     * 允许上传的 contentType 白名单，支持 {@code image/*} 通配；为空表示不限制普通类型。HTML、XML 与所有 {@code *+xml}
     * （含 SVG）、JavaScript 等浏览器会执行脚本的类型只有在这里逐项列出才允许上传（通配符与空白名单都不放行）；
     * 上传未给出 contentType 时按对象 key 的扩展名推断。
     */
    private List<String> allowedContentTypes = new ArrayList<>();

    /**
     * MinIO / OSS 预签名下载地址是否强制 {@code Content-Disposition: attachment}，让浏览器下载而不是在存储域名下直接渲染。
     * 需要在浏览器中内联预览（如图片直链在新标签打开）时可关闭；{@code <img>} 等嵌入方式不受影响。
     */
    private boolean presignedAttachment = true;

    /**
     * 当 {@code chaos.storage.provider=local} 时使用的本地可信存储根目录路径。
     */
    private String localRootPath = "";

    /**
     * 是否读取文件头按魔数核对内容类型：声明为 PNG、JPEG、GIF、WebP、PDF、GZIP、ZIP（含 docx/xlsx 等）而文件头不符时拒绝上传，
     * 内容实际是 HTML、SVG、XML 或可执行文件时按嗅探出的类型走 allowed-content-types 校验。
     * 关闭后只校验客户端声明的 contentType。
     */
    private boolean sniffContentType = true;

    /**
     * 是否允许签发预签名 PUT 直传地址（ObjectStorageClient#presignedPutUrl）。直传不经过应用服务，
     * max-object-size 与内容类型嗅探都无法在上传时生效，开启后业务必须在上传完成后用 stat 复核再登记对象。
     */
    private boolean presignedPutEnabled = false;

    /**
     * 本地对象存储（provider=local）的残留清理配置。
     */
    @Valid
    @NotNull(message = "chaos.storage.local-cleanup must not be null")
    private LocalCleanup localCleanup = new LocalCleanup();

    public boolean isSniffContentType() {
        return sniffContentType;
    }

    public void setSniffContentType(boolean sniffContentType) {
        this.sniffContentType = sniffContentType;
    }

    public boolean isPresignedPutEnabled() {
        return presignedPutEnabled;
    }

    public void setPresignedPutEnabled(boolean presignedPutEnabled) {
        this.presignedPutEnabled = presignedPutEnabled;
    }

    public LocalCleanup getLocalCleanup() {
        return localCleanup;
    }

    public void setLocalCleanup(LocalCleanup localCleanup) {
        this.localCleanup = localCleanup == null ? new LocalCleanup() : localCleanup;
    }

    public String getLocalRootPath() {
        return localRootPath;
    }

    public void setLocalRootPath(String localRootPath) {
        this.localRootPath = localRootPath == null ? "" : localRootPath.strip();
    }

    public DataSize getMaxObjectSize() {
        return maxObjectSize;
    }

    public void setMaxObjectSize(DataSize maxObjectSize) {
        this.maxObjectSize = maxObjectSize;
    }

    public List<String> getAllowedContentTypes() {
        return allowedContentTypes;
    }

    public void setAllowedContentTypes(List<String> allowedContentTypes) {
        this.allowedContentTypes = allowedContentTypes == null ? new ArrayList<>() : allowedContentTypes;
    }

    public boolean isPresignedAttachment() {
        return presignedAttachment;
    }

    public void setPresignedAttachment(boolean presignedAttachment) {
        this.presignedAttachment = presignedAttachment;
    }

    public Provider getProvider() {
        return provider;
    }

    public void setProvider(Provider provider) {
        this.provider = provider == null ? Provider.NONE : provider;
    }

    /**
     * 对象存储 provider。
     */
    /**
     * 本地对象存储残留清理：进程崩溃后留下的暂存文件和未完成的分片上传。
     */
    public static class LocalCleanup {

        /**
         * 是否定期清理本地对象存储的残留暂存文件与超时未完成的分片上传。
         */
        private boolean enabled = true;

        /**
         * 清理间隔；应用启动后一分钟内（不超过该间隔）执行第一轮。
         */
        @NotNull(message = "chaos.storage.local-cleanup.interval must not be null")
        private Duration interval = Duration.ofHours(1);

        /**
         * 暂存文件或分片上传超过该时长没有变动才视为残留并删除，应明显大于单次上传可能持续的时间。
         */
        @NotNull(message = "chaos.storage.local-cleanup.stale-after must not be null")
        private Duration staleAfter = Duration.ofHours(24);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getInterval() {
            return interval;
        }

        public void setInterval(Duration interval) {
            this.interval = interval;
        }

        public Duration getStaleAfter() {
            return staleAfter;
        }

        public void setStaleAfter(Duration staleAfter) {
            this.staleAfter = staleAfter;
        }
    }

    public enum Provider {
        /**
         * 不自动创建对象存储客户端。
         */
        NONE,
        /**
         * 使用阿里云 OSS。
         */
        OSS,
        /**
         * 使用 MinIO。
         */
        MINIO,
        /**
         * 使用受控本地文件系统存储（需配置 {@code chaos.storage.local-root-path}）。
         */
        LOCAL
    }
}
