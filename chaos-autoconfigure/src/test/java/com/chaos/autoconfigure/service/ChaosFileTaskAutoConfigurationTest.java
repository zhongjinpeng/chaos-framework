package com.chaos.autoconfigure.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.service.task.ExcelFileTaskHelper;
import com.chaos.service.task.FileTaskService;
import com.chaos.service.task.InMemoryFileTaskRepository;
import com.chaos.service.task.JdbcFileTaskRepository;
import com.chaos.service.task.actuate.FileTaskOpsEndpoint;
import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.local.LocalObjectStorageClient;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * 异步文件任务自动装配测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosFileTaskAutoConfigurationTest {

    @TempDir
    Path storageRoot;

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosFileTaskAutoConfiguration.class));

    @Test
    void shouldNotRegisterWithoutBucket() {
        contextRunner.withBean(ObjectStorageClient.class, () -> new LocalObjectStorageClient(storageRoot))
                .run(context -> assertThat(context).doesNotHaveBean(FileTaskService.class));
    }

    @Test
    void shouldRegisterWithMemoryStoreByDefault() {
        contextRunner.withBean(ObjectStorageClient.class, () -> new LocalObjectStorageClient(storageRoot))
                .withPropertyValues("chaos.service.file-task.bucket=exports")
                .run(context -> {
                    assertThat(context).hasSingleBean(FileTaskService.class);
                    assertThat(context).hasSingleBean(InMemoryFileTaskRepository.class);
                    assertThat(context).hasSingleBean(ExcelFileTaskHelper.class);
                    assertThat(context).hasSingleBean(PeriodicTaskLifecycle.class);
                    assertThat(context).doesNotHaveBean(FileTaskOpsEndpoint.class);
                });
    }

    @Test
    void shouldRegisterOpsEndpointOnlyWhenEnabled() {
        contextRunner.withBean(ObjectStorageClient.class, () -> new LocalObjectStorageClient(storageRoot))
                .withPropertyValues(
                        "chaos.service.file-task.bucket=exports",
                        "chaos.service.file-task.cleanup-interval=0s",
                        "chaos.service.file-task.ops-endpoint.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(FileTaskOpsEndpoint.class));
    }

    @Test
    void shouldUseJdbcStoreWhenConfigured() {
        contextRunner.withBean(ObjectStorageClient.class, () -> new LocalObjectStorageClient(storageRoot))
                .withBean(JdbcOperations.class, () -> mock(JdbcOperations.class))
                .withPropertyValues("chaos.service.file-task.bucket=exports", "chaos.service.file-task.store=jdbc")
                .run(context -> {
                    assertThat(context).hasSingleBean(JdbcFileTaskRepository.class);
                    assertThat(context).hasSingleBean(FileTaskService.class);
                });
    }

    @Test
    void shouldNotRegisterWithoutObjectStorage() {
        contextRunner.withPropertyValues("chaos.service.file-task.bucket=exports")
                .run(context -> assertThat(context).doesNotHaveBean(FileTaskService.class));
    }
}
