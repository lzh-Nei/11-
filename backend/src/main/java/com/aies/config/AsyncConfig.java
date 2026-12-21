package com.aies.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 异步任务线程池（报表导出等旁路能力）。
 */
@Configuration
@EnableAsync
public class AsyncConfig {

    /** 启动索引重建独占一个线程，任务完成后释放空闲线程。 */
    @Bean("searchReindexExecutor")
    public ThreadPoolTaskExecutor searchReindexExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setTaskDecorator(TracePropagation::wrap);
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setAllowCoreThreadTimeOut(true);
        executor.setDaemon(true);
        executor.setThreadNamePrefix("search-reindex-");
        return executor;
    }

    @Bean("reportExportExecutor")
    @org.springframework.context.annotation.Primary
    public ThreadPoolTaskExecutor reportExportExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setTaskDecorator(TracePropagation::wrap);
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("report-export-");
        executor.initialize();
        return executor;
    }
}
