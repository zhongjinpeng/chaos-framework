package com.chaos.storage;

import java.io.IOException;

/**
 * 上传内容超过 {@link StoragePolicy#maxObjectSize()} 时由限流输入流抛出。
 *
 * <p>单独成类是为了让各存储实现在翻译异常时认出它：这是调用方的输入不合法，不是存储后端故障，
 * 最终以 {@link IllegalArgumentException} 抛给调用方。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class ObjectSizeLimitExceededException extends IOException {

    private static final long serialVersionUID = 1L;

    /**
     * 创建超限异常。
     *
     * @param limit 大小上限，单位字节
     */
    public ObjectSizeLimitExceededException(long limit) {
        super("object size exceeds limit " + limit + " bytes");
    }

    /**
     * 在异常链中查找超限异常，找到时转换为 {@link IllegalArgumentException}。
     *
     * @param failure 存储实现捕获到的异常
     * @return 异常链中包含超限异常时返回对应的 {@link IllegalArgumentException}，否则返回 {@code null}
     */
    public static IllegalArgumentException asIllegalArgument(Throwable failure) {
        int depth = 0;
        for (Throwable current = failure; current != null && depth < 16; current = current.getCause(), depth++) {
            if (current instanceof ObjectSizeLimitExceededException) {
                return new IllegalArgumentException(current.getMessage(), failure);
            }
        }
        return null;
    }
}
