package com.aies.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 调度开关：全应用唯一 @EnableScheduling 入口。
 *
 * <p>调度线程池由 spring.task.scheduling.pool.size 配置（默认1线程会被ES重建等
 * 长任务拖住，任务关闭/补偿/告警互相阻塞）。</p>
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
