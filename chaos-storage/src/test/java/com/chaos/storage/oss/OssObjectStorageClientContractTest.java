package com.chaos.storage.oss;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.AbortMultipartUploadRequest;
import com.aliyun.oss.model.CompleteMultipartUploadRequest;
import com.aliyun.oss.model.CompleteMultipartUploadResult;
import com.aliyun.oss.model.CopyObjectResult;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.InitiateMultipartUploadRequest;
import com.aliyun.oss.model.InitiateMultipartUploadResult;
import com.aliyun.oss.model.ListObjectsRequest;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.OSSObjectSummary;
import com.aliyun.oss.model.ObjectListing;
import com.aliyun.oss.model.ObjectMetadata;
import com.aliyun.oss.model.PartETag;
import com.aliyun.oss.model.PutObjectResult;
import com.aliyun.oss.model.UploadPartRequest;
import com.aliyun.oss.model.UploadPartResult;
import com.aliyun.oss.model.VoidResult;
import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.ObjectStorageClientContractTest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;

/**
 * OSS 实现的契约测试：用内存替身代替 {@link OSS} 客户端，替身按 OSS 语义应答（对象不存在返回 {@code NoSuchKey}，
 * 分片上传不存在返回 {@code NoSuchUpload}，分片缺失返回 {@code InvalidPart}）。
 */
class OssObjectStorageClientContractTest extends ObjectStorageClientContractTest {

    private final Map<String, StoredObject> objects = new TreeMap<>();

    private final Map<String, PendingUpload> uploads = new HashMap<>();

    private OssObjectStorageClient client;

    @BeforeEach
    void setUp() {
        objects.clear();
        uploads.clear();
        OSS oss = mock(OSS.class);
        when(oss.putObject(anyString(), anyString(), any(InputStream.class), any(ObjectMetadata.class)))
                .thenAnswer(invocation -> {
                    ObjectMetadata metadata = invocation.getArgument(3);
                    InputStream content = invocation.getArgument(2);
                    store(invocation.getArgument(0), invocation.getArgument(1), readAll(content),
                            metadata.getContentType(), metadata.getUserMetadata());
                    return new PutObjectResult();
                });
        when(oss.getObject(anyString(), anyString())).thenAnswer(invocation -> {
            StoredObject stored = require(invocation.getArgument(0), invocation.getArgument(1));
            OSSObject object = new OSSObject();
            object.setObjectContent(new ByteArrayInputStream(stored.content()));
            return object;
        });
        when(oss.deleteObject(anyString(), anyString())).thenAnswer(invocation -> {
            objects.remove(id(invocation.getArgument(0), invocation.getArgument(1)));
            return new VoidResult();
        });
        when(oss.getObjectMetadata(anyString(), anyString())).thenAnswer(invocation -> {
            StoredObject stored = require(invocation.getArgument(0), invocation.getArgument(1));
            ObjectMetadata metadata = new ObjectMetadata();
            metadata.setContentLength(stored.content().length);
            if (stored.contentType() != null) {
                metadata.setContentType(stored.contentType());
            }
            metadata.setLastModified(stored.modified());
            metadata.setHeader("ETag", "\"etag-" + stored.content().length + "\"");
            metadata.setUserMetadata(new HashMap<>(stored.userMetadata()));
            return metadata;
        });
        when(oss.listObjects(any(ListObjectsRequest.class))).thenAnswer(invocation -> {
            ListObjectsRequest request = invocation.getArgument(0);
            String scope = request.getBucketName() + "\n";
            ObjectListing listing = new ObjectListing();
            for (Map.Entry<String, StoredObject> entry : objects.entrySet()) {
                if (!entry.getKey().startsWith(scope)) {
                    continue;
                }
                String key = entry.getKey().substring(scope.length());
                if (request.getPrefix() != null && !key.startsWith(request.getPrefix())) {
                    continue;
                }
                if (request.getMarker() != null && key.compareTo(request.getMarker()) <= 0) {
                    continue;
                }
                if (listing.getObjectSummaries().size() == request.getMaxKeys()) {
                    listing.setTruncated(true);
                    List<OSSObjectSummary> page = listing.getObjectSummaries();
                    listing.setNextMarker(page.get(page.size() - 1).getKey());
                    break;
                }
                OSSObjectSummary summary = new OSSObjectSummary();
                summary.setBucketName(request.getBucketName());
                summary.setKey(key);
                summary.setSize(entry.getValue().content().length);
                summary.setLastModified(entry.getValue().modified());
                summary.setETag("etag-" + entry.getValue().content().length);
                listing.addObjectSummary(summary);
            }
            return listing;
        });
        when(oss.copyObject(anyString(), anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            StoredObject source = require(invocation.getArgument(0), invocation.getArgument(1));
            store(invocation.getArgument(2), invocation.getArgument(3), source.content(), source.contentType(),
                    source.userMetadata());
            return new CopyObjectResult();
        });
        when(oss.initiateMultipartUpload(any(InitiateMultipartUploadRequest.class))).thenAnswer(invocation -> {
            InitiateMultipartUploadRequest request = invocation.getArgument(0);
            String uploadId = UUID.randomUUID().toString();
            uploads.put(uploadId, new PendingUpload(id(request.getBucketName(), request.getKey()),
                    request.getObjectMetadata().getContentType(), new TreeMap<>()));
            InitiateMultipartUploadResult result = new InitiateMultipartUploadResult();
            result.setUploadId(uploadId);
            return result;
        });
        when(oss.uploadPart(any(UploadPartRequest.class))).thenAnswer(invocation -> {
            UploadPartRequest request = invocation.getArgument(0);
            PendingUpload upload = requireUpload(request.getUploadId(), request.getBucketName(), request.getKey());
            byte[] content = readAll(request.getInputStream());
            upload.parts().put(request.getPartNumber(), content);
            UploadPartResult result = new UploadPartResult();
            result.setPartNumber(request.getPartNumber());
            result.setETag("\"part-" + request.getPartNumber() + "\"");
            return result;
        });
        when(oss.completeMultipartUpload(any(CompleteMultipartUploadRequest.class))).thenAnswer(invocation -> {
            CompleteMultipartUploadRequest request = invocation.getArgument(0);
            PendingUpload upload = requireUpload(request.getUploadId(), request.getBucketName(), request.getKey());
            ByteArrayOutputStream merged = new ByteArrayOutputStream();
            List<PartETag> tags = request.getPartETags().stream()
                    .sorted(Comparator.comparingInt(PartETag::getPartNumber)).toList();
            for (PartETag tag : tags) {
                byte[] part = upload.parts().get(tag.getPartNumber());
                if (part == null) {
                    throw new OSSException("part not found", "InvalidPart", "request-id", "host-id", null, null,
                            "POST");
                }
                merged.write(part);
            }
            uploads.remove(request.getUploadId());
            store(request.getBucketName(), request.getKey(), merged.toByteArray(), upload.contentType(), Map.of());
            return new CompleteMultipartUploadResult();
        });
        when(oss.abortMultipartUpload(any(AbortMultipartUploadRequest.class))).thenAnswer(invocation -> {
            AbortMultipartUploadRequest request = invocation.getArgument(0);
            requireUpload(request.getUploadId(), request.getBucketName(), request.getKey());
            uploads.remove(request.getUploadId());
            return new VoidResult();
        });
        when(oss.generatePresignedUrl(any(GeneratePresignedUrlRequest.class))).thenAnswer(invocation -> {
            GeneratePresignedUrlRequest request = invocation.getArgument(0);
            return URI.create("https://oss.local/" + request.getBucketName() + "/" + request.getKey()
                    + "?method=" + request.getMethod()).toURL();
        });
        client = new OssObjectStorageClient(oss);
    }

    @Override
    protected ObjectStorageClient client() {
        return client;
    }

    private void store(String bucket, String key, byte[] content, String contentType,
            Map<String, String> userMetadata) {
        objects.put(id(bucket, key), new StoredObject(content, contentType,
                userMetadata == null ? Map.of() : Map.copyOf(userMetadata), new Date()));
    }

    private StoredObject require(String bucket, String key) {
        StoredObject stored = objects.get(id(bucket, key));
        if (stored == null) {
            throw new OSSException("The specified key does not exist.", "NoSuchKey", "request-id", "host-id", null,
                    null, "GET");
        }
        return stored;
    }

    private PendingUpload requireUpload(String uploadId, String bucket, String key) {
        PendingUpload upload = uploads.get(uploadId);
        if (upload == null || !upload.target().equals(id(bucket, key))) {
            throw new OSSException("The specified upload does not exist.", "NoSuchUpload", "request-id", "host-id",
                    null, null, "PUT");
        }
        return upload;
    }

    /**
     * 与真实 SDK 一致：读取上传内容失败时包装成 ClientException。
     */
    private static byte[] readAll(InputStream content) {
        try {
            return content.readAllBytes();
        } catch (java.io.IOException ex) {
            throw new com.aliyun.oss.ClientException(ex);
        }
    }

    private static String id(String bucket, String key) {
        return bucket + "\n" + key;
    }

    private record StoredObject(byte[] content, String contentType, Map<String, String> userMetadata, Date modified) {
    }

    private record PendingUpload(String target, String contentType, Map<Integer, byte[]> parts) {
    }
}
