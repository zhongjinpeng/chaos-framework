package com.chaos.storage;

import java.io.InputStream;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 应用服务使用的对象存储端口。
 *
 * <p>实现都在本模块内：本地卷 {@code com.chaos.storage.local}、MinIO {@code com.chaos.storage.minio}、
 * 阿里云 OSS {@code com.chaos.storage.oss}（MinIO 与 OSS 的 SDK 是可选依赖）。实现必须通过
 * {@link ObjectStorageArguments} 校验 bucket、objectKey 和预签名 TTL。</p>
 *
 * <p>错误约定（三个内置后端一致）：</p>
 * <ul>
 *     <li>参数非法或上传策略不允许：{@link IllegalArgumentException}；</li>
 *     <li>后端运行期错误：{@link ObjectStorageException}，对象不存在时类别为
 *     {@link ObjectStorageException.Category#NOT_FOUND}；</li>
 *     <li>后端不支持的可选操作：{@link UnsupportedOperationException}。</li>
 * </ul>
 *
 * <p>4.4.0 新增的方法都带默认实现（抛出 {@link UnsupportedOperationException}），已有的自定义实现无需修改即可编译。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface ObjectStorageClient {

    /**
     * {@link #list(String, String, String, int)} 单页条数上限。
     *
     * @since 4.4.0
     */
    int MAX_LIST_LIMIT = 1000;

    /**
     * 存储对象并返回对象元数据。
     *
     * <p>输入流由调用方负责关闭。返回的 {@link FileObject#size()} 是实际写入的字节数。</p>
     *
     * @param size 对象大小；未知时传 {@code -1}，实现会使用分块上传
     */
    FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType);

    /**
     * 存储对象并附带用户元数据。
     *
     * @param bucket 存储桶
     * @param objectKey 对象 key
     * @param inputStream 对象内容，由调用方负责关闭
     * @param size 对象大小；未知时传 {@code -1}
     * @param contentType 内容类型，可为空
     * @param userMetadata 用户元数据，key 只允许字母、数字、{@code -}、{@code _}、{@code .}（不区分大小写，按小写保存）；
     *                     为空时等价于 {@link #put(String, String, InputStream, long, String)}
     * @return 对象元数据，{@code size} 为实际写入的字节数
     * @throws UnsupportedOperationException 实现不支持用户元数据且 {@code userMetadata} 非空
     * @since 4.4.0
     */
    default FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType,
            Map<String, String> userMetadata) {
        if (userMetadata == null || userMetadata.isEmpty()) {
            return put(bucket, objectKey, inputStream, size, contentType);
        }
        throw unsupported("user metadata");
    }

    /**
     * 打开对象输入流，调用方负责关闭。
     *
     * @throws ObjectStorageException 对象不存在（{@code NOT_FOUND}）或后端错误
     */
    InputStream get(String bucket, String objectKey);

    /**
     * 删除对象；对象不存在时幂等成功。
     */
    void delete(String bucket, String objectKey);

    /**
     * 创建临时 GET 访问 URL。
     *
     * @param ttl 有效期，必须在 1 秒到 7 天之间
     */
    URL presignedGetUrl(String bucket, String objectKey, Duration ttl);

    /**
     * 查询对象元数据。
     *
     * @param bucket 存储桶
     * @param objectKey 对象 key
     * @return 后端记录的对象元数据
     * @throws ObjectStorageException 对象不存在（{@code NOT_FOUND}）或后端错误
     * @since 4.4.0
     */
    default ObjectStat stat(String bucket, String objectKey) {
        throw unsupported("stat");
    }

    /**
     * 判断对象是否存在。
     *
     * @param bucket 存储桶
     * @param objectKey 对象 key
     * @return 对象存在返回 {@code true}；对象或存储桶不存在返回 {@code false}
     * @throws ObjectStorageException 除不存在以外的后端错误
     * @since 4.4.0
     */
    default boolean exists(String bucket, String objectKey) {
        try {
            stat(bucket, objectKey);
            return true;
        } catch (ObjectStorageException ex) {
            if (ex.isNotFound()) {
                return false;
            }
            throw ex;
        }
    }

    /**
     * 按前缀分页列出对象（递归，不按 {@code /} 折叠目录），结果按 objectKey 字典序升序。
     *
     * @param bucket 存储桶
     * @param prefix objectKey 前缀，为空表示整个存储桶
     * @param cursor 上一页返回的 {@link ObjectListing#nextCursor()}，第一页传 {@code null}
     * @param limit 单页条数，1 到 {@link #MAX_LIST_LIMIT}
     * @return 一页对象；存储桶为空或不存在时返回空页
     * @since 4.4.0
     */
    default ObjectListing list(String bucket, String prefix, String cursor, int limit) {
        throw unsupported("list");
    }

    /**
     * 在存储后端内复制对象（不经过应用内存），内容类型与用户元数据随对象一起复制；目标已存在时覆盖。
     *
     * @param sourceBucket 源存储桶
     * @param sourceKey 源对象 key
     * @param targetBucket 目标存储桶
     * @param targetKey 目标对象 key
     * @return 目标对象元数据
     * @throws ObjectStorageException 源对象不存在（{@code NOT_FOUND}）或后端错误
     * @since 4.4.0
     */
    default FileObject copy(String sourceBucket, String sourceKey, String targetBucket, String targetKey) {
        throw unsupported("copy");
    }

    /**
     * 创建临时 PUT 直传 URL：客户端拿到地址后直接把文件 PUT 到存储后端，不经过应用服务。
     *
     * <p>直传绕过应用服务，服务端无法在上传时校验大小和内容。业务应在客户端上传完成后调用
     * {@link #stat(String, String)} 复核大小与类型，再把对象登记为可用；客户端 PUT 时必须带上与这里相同的
     * {@code Content-Type} 请求头。</p>
     *
     * @param bucket 存储桶
     * @param objectKey 对象 key，应由服务端生成
     * @param ttl 有效期，必须在 1 秒到 7 天之间
     * @param contentType 客户端上传时使用的内容类型，可为空
     * @return 预签名 PUT 地址
     * @throws UnsupportedOperationException 后端没有可公开访问的地址（如本地卷）
     * @since 4.4.0
     */
    default URL presignedPutUrl(String bucket, String objectKey, Duration ttl, String contentType) {
        throw unsupported("presigned PUT url");
    }

    /**
     * 开始一次分片上传。
     *
     * <p>分片上传用于大文件：依次（或并发）调用 {@link #uploadPart}，最后调用 {@link #completeMultipartUpload}
     * 合并；放弃时调用 {@link #abortMultipartUpload} 释放已上传的分片。除最后一片外，每片不得小于 5 MiB
     * （MinIO / OSS 的限制，本地卷不限制）。</p>
     *
     * @param bucket 存储桶
     * @param objectKey 最终对象 key
     * @param contentType 最终对象的内容类型，可为空
     * @return 分片上传 ID
     * @since 4.4.0
     */
    default String initiateMultipartUpload(String bucket, String objectKey, String contentType) {
        throw unsupported("multipart upload");
    }

    /**
     * 上传一个分片；同一分片号重复上传时后者覆盖前者。
     *
     * @param bucket 存储桶
     * @param objectKey 最终对象 key
     * @param uploadId {@link #initiateMultipartUpload} 返回的 ID
     * @param partNumber 分片号，1 到 10000
     * @param inputStream 分片内容，由调用方负责关闭
     * @param size 分片大小；未知时传 {@code -1}（实现会先缓冲整片，请控制分片大小）
     * @return 已上传分片，完成时原样传回
     * @throws ObjectStorageException 分片上传不存在（{@code NOT_FOUND}）或后端错误
     * @since 4.4.0
     */
    default UploadedPart uploadPart(String bucket, String objectKey, String uploadId, int partNumber,
            InputStream inputStream, long size) {
        throw unsupported("multipart upload");
    }

    /**
     * 按分片号顺序合并分片，生成最终对象。
     *
     * @param bucket 存储桶
     * @param objectKey 最终对象 key
     * @param uploadId 分片上传 ID
     * @param parts 要合并的分片，不能为空；实现按分片号升序合并
     * @return 最终对象元数据，{@code size} 为合并后的实际字节数
     * @throws ObjectStorageException 分片上传不存在（{@code NOT_FOUND}）、分片缺失或过小（{@code INVALID_ARGUMENT}）或后端错误
     * @since 4.4.0
     */
    default FileObject completeMultipartUpload(String bucket, String objectKey, String uploadId,
            List<UploadedPart> parts) {
        throw unsupported("multipart upload");
    }

    /**
     * 放弃分片上传并删除已上传的分片；分片上传不存在时幂等成功。
     *
     * @param bucket 存储桶
     * @param objectKey 最终对象 key
     * @param uploadId 分片上传 ID
     * @since 4.4.0
     */
    default void abortMultipartUpload(String bucket, String objectKey, String uploadId) {
        throw unsupported("multipart upload");
    }

    private UnsupportedOperationException unsupported(String operation) {
        return new UnsupportedOperationException(getClass().getSimpleName() + " does not support " + operation);
    }
}
