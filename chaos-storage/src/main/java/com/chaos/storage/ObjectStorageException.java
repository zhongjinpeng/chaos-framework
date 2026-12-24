package com.chaos.storage;

/**
 * 对象存储统一异常。
 *
 * <p>Local、MinIO、OSS 三个后端的运行期错误都翻译成该异常，调用方按 {@link #category()} 分支，
 * 不需要认识厂商 SDK 的异常类型；原始异常保留在 {@link #getCause()}。参数非法（bucket、objectKey、TTL、
 * 上传策略不允许）仍然抛出 {@link IllegalArgumentException}，后端不支持的可选操作抛出
 * {@link UnsupportedOperationException}。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class ObjectStorageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final Category category;

    private final String bucket;

    private final String objectKey;

    /**
     * 创建对象存储异常。
     *
     * @param category 错误类别，为 {@code null} 时按 {@link Category#UNKNOWN}
     * @param bucket 存储桶，可为空
     * @param objectKey 对象 key，可为空
     * @param message 错误描述
     * @param cause 原始异常，可为空
     */
    public ObjectStorageException(Category category, String bucket, String objectKey, String message,
            Throwable cause) {
        super(message, cause);
        this.category = category == null ? Category.UNKNOWN : category;
        this.bucket = bucket;
        this.objectKey = objectKey;
    }

    /**
     * 创建对象（或存储桶、分片上传）不存在的异常。
     *
     * @param bucket 存储桶
     * @param objectKey 对象 key
     * @param cause 原始异常，可为空
     * @return 类别为 {@link Category#NOT_FOUND} 的异常
     */
    public static ObjectStorageException notFound(String bucket, String objectKey, Throwable cause) {
        return new ObjectStorageException(Category.NOT_FOUND, bucket, objectKey,
                "object not found: " + bucket + "/" + objectKey, cause);
    }

    /**
     * 错误类别。
     *
     * @return 错误类别，不为空
     */
    public Category category() {
        return category;
    }

    /**
     * 出错的存储桶。
     *
     * @return 存储桶，可能为空
     */
    public String bucket() {
        return bucket;
    }

    /**
     * 出错的对象 key。
     *
     * @return 对象 key，可能为空
     */
    public String objectKey() {
        return objectKey;
    }

    /**
     * 是否为对象不存在。
     *
     * @return 类别为 {@link Category#NOT_FOUND} 时返回 {@code true}
     */
    public boolean isNotFound() {
        return category == Category.NOT_FOUND;
    }

    /**
     * 对象存储错误类别。
     */
    public enum Category {

        /**
         * 对象、存储桶或分片上传不存在。
         */
        NOT_FOUND,

        /**
         * 凭据无效或没有权限。
         */
        ACCESS_DENIED,

        /**
         * 后端拒绝了请求参数（如分片过小、分片号非法）。
         */
        INVALID_ARGUMENT,

        /**
         * 后端暂时不可用：网络错误、超时、限流、服务端 5xx；可以重试。
         */
        UNAVAILABLE,

        /**
         * 无法归类的错误。
         */
        UNKNOWN
    }
}
