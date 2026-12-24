package com.chaos.storage.local;

import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.ObjectStorageClientContractTest;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/**
 * 本地卷实现的契约测试。
 */
class LocalObjectStorageClientContractTest extends ObjectStorageClientContractTest {

    @TempDir
    Path root;

    private LocalObjectStorageClient client;

    @BeforeEach
    void setUp() {
        client = new LocalObjectStorageClient(root);
    }

    @Override
    protected ObjectStorageClient client() {
        return client;
    }

    @Override
    protected boolean supportsPresignedUrl() {
        return false;
    }

    @Override
    protected boolean listReturnsContentType() {
        return true;
    }
}
