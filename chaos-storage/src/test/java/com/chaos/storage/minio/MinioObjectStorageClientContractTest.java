package com.chaos.storage.minio;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.ObjectStorageClientContractTest;
import io.minio.ComposeObjectArgs;
import io.minio.ComposeSource;
import io.minio.CopyObjectArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.ErrorResponse;
import io.minio.messages.Item;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import okhttp3.Headers;
import org.junit.jupiter.api.BeforeEach;

/**
 * MinIO 实现的契约测试：用内存替身代替 {@link MinioClient}，替身按 S3 语义应答（对象不存在返回 {@code NoSuchKey}）。
 */
class MinioObjectStorageClientContractTest extends ObjectStorageClientContractTest {

    private final Map<String, StoredObject> objects = new TreeMap<>();

    private MinioObjectStorageClient client;

    @BeforeEach
    void setUp() throws Exception {
        objects.clear();
        MinioClient minio = mock(MinioClient.class);
        when(minio.putObject(any(PutObjectArgs.class))).thenAnswer(invocation -> {
            PutObjectArgs args = invocation.getArgument(0);
            Map<String, String> userMetadata = new HashMap<>();
            // SDK 发送时带 x-amz-meta- 前缀，stat 返回时去掉
            args.userMetadata().forEach((name, value) -> userMetadata.put(
                    name.toLowerCase(java.util.Locale.ROOT).replaceFirst("^x-amz-meta-", ""), value));
            return store(args.bucket(), args.object(), args.stream().readAllBytes(), args.contentType(), userMetadata);
        });
        when(minio.getObject(any(GetObjectArgs.class))).thenAnswer(invocation -> {
            GetObjectArgs args = invocation.getArgument(0);
            StoredObject stored = require(args.bucket(), args.object());
            return new GetObjectResponse(Headers.of(), args.bucket(), null, args.object(),
                    new ByteArrayInputStream(stored.content()));
        });
        when(minio.statObject(any(StatObjectArgs.class))).thenAnswer(invocation -> {
            StatObjectArgs args = invocation.getArgument(0);
            StoredObject stored = require(args.bucket(), args.object());
            StatObjectResponse response = mock(StatObjectResponse.class);
            when(response.size()).thenReturn((long) stored.content().length);
            when(response.contentType()).thenReturn(stored.contentType());
            when(response.etag()).thenReturn("\"etag-" + stored.content().length + "\"");
            when(response.lastModified()).thenReturn(stored.modified());
            when(response.userMetadata()).thenReturn(stored.userMetadata());
            return response;
        });
        org.mockito.Mockito.doAnswer(invocation -> {
            RemoveObjectArgs args = invocation.getArgument(0);
            objects.remove(id(args.bucket(), args.object()));
            return null;
        }).when(minio).removeObject(any(RemoveObjectArgs.class));
        when(minio.listObjects(any(ListObjectsArgs.class))).thenAnswer(invocation -> {
            ListObjectsArgs args = invocation.getArgument(0);
            String scope = args.bucket() + "\n";
            List<Result<Item>> results = new ArrayList<>();
            objects.forEach((id, stored) -> {
                if (!id.startsWith(scope)) {
                    return;
                }
                String key = id.substring(scope.length());
                if (args.prefix() != null && !key.startsWith(args.prefix())) {
                    return;
                }
                if (args.startAfter() != null && !args.startAfter().isEmpty() && key.compareTo(args.startAfter()) <= 0) {
                    return;
                }
                Item item = mock(Item.class);
                when(item.objectName()).thenReturn(key);
                when(item.size()).thenReturn((long) stored.content().length);
                when(item.lastModified()).thenReturn(stored.modified());
                when(item.etag()).thenReturn("\"etag-" + stored.content().length + "\"");
                results.add(new Result<>(item));
            });
            return results;
        });
        when(minio.copyObject(any(CopyObjectArgs.class))).thenAnswer(invocation -> {
            CopyObjectArgs args = invocation.getArgument(0);
            StoredObject source = require(args.source().bucket(), args.source().object());
            return store(args.bucket(), args.object(), source.content(), source.contentType(), source.userMetadata());
        });
        when(minio.composeObject(any(ComposeObjectArgs.class))).thenAnswer(invocation -> {
            ComposeObjectArgs args = invocation.getArgument(0);
            ByteArrayOutputStream merged = new ByteArrayOutputStream();
            for (ComposeSource source : args.sources()) {
                merged.write(require(source.bucket(), source.object()).content());
            }
            String contentType = args.headers().get("Content-Type").stream().findFirst().orElse(null);
            return store(args.bucket(), args.object(), merged.toByteArray(), contentType, Map.of());
        });
        when(minio.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class))).thenAnswer(invocation -> {
            GetPresignedObjectUrlArgs args = invocation.getArgument(0);
            return "https://minio.local/" + args.bucket() + "/" + args.object() + "?X-Amz-Method=" + args.method();
        });
        client = new MinioObjectStorageClient(minio);
    }

    @Override
    protected ObjectStorageClient client() {
        return client;
    }

    private ObjectWriteResponse store(String bucket, String key, byte[] content, String contentType,
            Map<String, String> userMetadata) {
        objects.put(id(bucket, key), new StoredObject(content, contentType, Map.copyOf(userMetadata),
                ZonedDateTime.now()));
        return new ObjectWriteResponse(Headers.of(), bucket, null, key, "\"etag-" + content.length + "\"", null);
    }

    private StoredObject require(String bucket, String key) throws ErrorResponseException {
        StoredObject stored = objects.get(id(bucket, key));
        if (stored == null) {
            ErrorResponseException missing = mock(ErrorResponseException.class);
            when(missing.errorResponse()).thenReturn(
                    new ErrorResponse("NoSuchKey", "The specified key does not exist.", bucket, key, null, null, null));
            throw missing;
        }
        return stored;
    }

    private static String id(String bucket, String key) {
        return bucket + "\n" + key;
    }

    private record StoredObject(byte[] content, String contentType, Map<String, String> userMetadata,
            ZonedDateTime modified) {
    }
}
