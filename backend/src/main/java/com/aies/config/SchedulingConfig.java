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
@EnableScheduling // 开启 Spring 定时任务开关：项目里所有 @Scheduled 方法由它统一调度（全项目唯一入口）
public class SchedulingConfig {
}
