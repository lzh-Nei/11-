package com.aies.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 存储配置。
 *
 * <p>该类用于集中管理文件存储相关的配置项，
 * 通过 Spring Boot 的 @ConfigurationProperties 机制，
 * 可以将配置文件（application.yml / application.properties）中
 * 以 "filestore" 为前缀的配置项自动绑定到本类的字段上。</p>
 *
 * <p>配置示例（application.yml）：</p>
 * <pre>
 * filestore:
 *   base-dir: /data/storage
 * </pre>
 *
 * <p>使用前需要在配置类或启动类上添加 @EnableConfigurationProperties(FileStoreProperties.class)
 * 或使用 @ConfigurationPropertiesScan 启用配置绑定。</p>
 */
@ConfigurationProperties(prefix = "filestore")
public class FileStoreProperties {

    /**
     * 存储根目录。
     *
     * <p>所有上传/存储的文件都存放在该目录之下。
     * 对应配置文件中的 "filestore.base-dir" 配置项。</p>
     *
     * <p>默认值为 "./storage"，即当前工作目录下的 storage 文件夹。</p>
     */
    private String baseDir = "./storage";

    /**
     * 获取存储根目录路径。
     *
     * @return 存储根目录的路径字符串
     */
    public String getBaseDir() {
        return baseDir;
    }

    /**
     * 设置存储根目录路径。
     *
     * <p>由 Spring Boot 在启动时自动调用，
     * 将配置文件中的 "filestore.base-dir" 的值注入进来。</p>
     *
     * @param baseDir 存储根目录的路径字符串
     */
    public void setBaseDir(String baseDir) {
        this.baseDir = baseDir;
    }
}

