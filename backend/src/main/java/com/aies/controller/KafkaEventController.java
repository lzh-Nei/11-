package com.aies.controller;

import com.aies.common.PermissionConstants;
import com.aies.common.Result;
import com.aies.service.KafkaEventProducer;
import com.aies.service.KafkaEventStore;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Kafka 事件总线演示/运维接口（课程答辩 Kafka 部分的可视化入口）。
 *
 * <p>全部接口需 {@code system:config} 权限（与 /api/admin/mq/status 同口径），
 * 且仅在 {@code aies.kafka.enabled=true} 时装配；关闭时这些路径不存在，
 * 由 Spring Security 统一按 401/404 处理，不会暴露内部状态。</p>
 */
@RestController
@RequestMapping("/api/admin/kafka")
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "aies.kafka", name = "enabled", havingValue = "true")
public class KafkaEventController {

    private final KafkaEventProducer producer;
    private final KafkaEventStore store;
    private final StringRedisTemplate redis;

    @Value("${aies.kafka.enabled}")
    private boolean enabled;

    @Value("${aies.kafka.topic}")
    private String topic;

    @Value("${aies.kafka.dlt-topic}")
    private String dltTopic;

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    @Value("${spring.kafka.consumer.group-id}")
    private String groupId;

    @Value("${spring.kafka.listener.concurrency:2}")
    private int concurrency;

    /** 事件总线状态：拓扑 + Redis 账本统计（一个接口讲清"框架/技术栈/接口"） */
    @PreAuthorize("hasAuthority('" + PermissionConstants.SYSTEM_CONFIG + "')")
    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("framework", "Spring Kafka (KafkaTemplate + @KafkaListener)");
        data.put("bootstrapServers", bootstrapServers);
        data.put("topic", topic);
        data.put("dltTopic", dltTopic);
        data.put("consumerGroup", groupId);
        data.put("consumerConcurrency", concurrency);
        data.put("ackMode", "manual_immediate");
        data.put("redisKeyCount", store.keyCount());
        data.put("stats", store.stats());
        return Result.success(data);
    }

    /** 最近 20 条消费事件（来自 Redis List aies:kafka:recent） */
    @PreAuthorize("hasAuthority('" + PermissionConstants.SYSTEM_CONFIG + "')")
    @GetMapping("/events")
    public Result<List<Map<String, Object>>> events() {
        return Result.success(store.recentEvents());
    }

    /** 单条事件明细（Redis String aies:kafka:event:{eventId}） */
    @PreAuthorize("hasAuthority('" + PermissionConstants.SYSTEM_CONFIG + "')")
    @GetMapping("/events/{eventId}")
    public Result<String> event(@PathVariable("eventId") String eventId) {
        return Result.success(redis.opsForValue().get("aies:kafka:event:" + eventId));
    }

    /**
     * 手动发布一条演示事件（答辩现场演示"生产 → 消费 → Redis 账本"全链路）。
     *
     * <p>示例：POST /api/admin/kafka/events?submissionId=1&amp;taskId=1&amp;eventType=DEMO</p>
     */
    @PreAuthorize("hasAuthority('" + PermissionConstants.SYSTEM_CONFIG + "')")
    @PostMapping("/events")
    public Result<Map<String, Object>> publish(
            @RequestParam long submissionId,
            @RequestParam(defaultValue = "0") long studentId,
            @RequestParam(defaultValue = "0") long taskId,
            @RequestParam(defaultValue = "DEMO") String eventType) {
        String eventId = producer.publish(submissionId, studentId, taskId, eventType);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", eventId);
        data.put("key", String.valueOf(submissionId));
        data.put("topic", topic);
        data.put("eventType", eventType);
        return Result.success(data);
    }
}
