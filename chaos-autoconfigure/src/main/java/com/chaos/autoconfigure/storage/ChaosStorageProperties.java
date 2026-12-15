package com.chaos.autoconfigure.storage;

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
