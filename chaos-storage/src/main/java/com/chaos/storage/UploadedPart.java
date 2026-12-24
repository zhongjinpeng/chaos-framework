package com.chaos.storage;

/**
 * 分片上传中已上传的一个分片。
 *
 * @param partNumber 分片号，从 1 开始
 * @param etag 后端返回的分片标签，完成上传时原样传回
 * @param size 分片实际字节数
 * @author Michael
 * @since 4.4.0
 */
public record UploadedPart(int partNumber, String etag, long size) {
}
