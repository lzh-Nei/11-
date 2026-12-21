package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.config.FileStorageProperties;
import com.aies.config.FileStoreProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 只在临时目录读写，MinIO 测试只装配客户端，不连接远程桶。 */
class StorageModeTest {
    @TempDir
    Path folder;

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withBean(FileStoreProperties.class, () -> {
                    FileStoreProperties local = new FileStoreProperties();
                    local.setBaseDir(folder.resolve("文件 storage").toString());
                    return local;
                })
                .withBean(FileStorageProperties.class, () -> {
                    FileStorageProperties props = new FileStorageProperties();
                    props.setEndpoint("http://127.0.0.1:9000");
                    props.setAccessKey("test-user");
                    props.setSecretKey("test-only-value");
                    return props;
                })
                .withUserConfiguration(LocalFileStorage.class, MinioFileStorage.class);
    }

    @Test
    void localByDefaultSupportsNestedKeysAndBlocksTraversal() {
        context().run(ctx -> {
            assertThat(ctx).hasSingleBean(FileStorage.class);
            FileStorage store = ctx.getBean(FileStorage.class);
            assertThat(store).isInstanceOf(LocalFileStorage.class);
            byte[] bytes = "答辩资料".getBytes(StandardCharsets.UTF_8);
            String key = store.store("parsed/sample.txt", new ByteArrayInputStream(bytes), bytes.length);
            assertThat(store.size(key)).isEqualTo(bytes.length);
            try (var stream = store.openStream(key)) {
                assertThat(stream.readAllBytes()).isEqualTo(bytes);
            }
            assertThatThrownBy(() -> store.openStream("parsed/../sample.txt"))
                    .isInstanceOf(BusinessException.class);
        });
    }

    @Test
    void minioModeSelectsOnlyObjectStorage() {
        context().withPropertyValues("filestorage.mode=minio").run(ctx -> {
            assertThat(ctx).hasSingleBean(FileStorage.class);
            assertThat(ctx.getBean(FileStorage.class)).isInstanceOf(MinioFileStorage.class);
        });
    }
}
