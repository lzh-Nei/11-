package com.aies.service;

import com.aies.model.SubmissionEvent;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Kafka 事件的 Redis 侧账本（Redis × Kafka 联动点）。
 *
 * <p>把"消费结果"写回 Redis，使答辩演示可以直接用 HTTP 接口观察事件流，
 * 而不用去 broker 敲命令行；同时提供发布/消费/重复/失败的原子计数（INCR）。</p>
 *
 * <p>Key 规范：
 * <ul>
 *   <li>{@code aies:kafka:event:{eventId}} — 事件明细 JSON，TTL 24h</li>
 *   <li>{@code aies:kafka:recent} — 最近 20 条事件明细（List，leftPush + trim）</li>
 *   <li>{@code aies:kafka:stat:*} — 原子计数（published/consumed/duplicate/failed）</li>
 * </ul>
 * </p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaEventStore {

    private static final String EVENT_KEY_PREFIX = "aies:kafka:event:";
    private static final String RECENT_KEY = "aies:kafka:recent";
    private static final String STAT_PREFIX = "aies:kafka:stat:";
    private static final Duration EVENT_TTL = Duration.ofHours(24);
    private static final int RECENT_LIMIT = 20;

    private static final List<String> STAT_KEYS =
            List.of("published", "consumed", "duplicate", "failed");

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final EventJournal journal;
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> SAVE =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
                    if redis.call('exists',KEYS[1]) == 1 then return 0 end
                    redis.call('lpush',KEYS[2],ARGV[1])
                    redis.call('ltrim',KEYS[2],0,tonumber(ARGV[3])-1)
                    redis.call('incr',KEYS[3])
                    redis.call('set',KEYS[1],ARGV[1],'EX',ARGV[2])
                    return 1
                    """, Long.class);

    /** 发布成功计数（生产者回调中调用） */
    public void recordPublished() {
        increment("published");
    }

    /** 消费成功：明细落 Redis + 最近列表 + 计数 */
    public void recordConsumed(SubmissionEvent event, int partition, long offset) {
        try {
            if (journal.consumed(event.eventId())) {
                recordDuplicate();
                return;
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("eventId", event.eventId());
            detail.put("submissionId", event.submissionId());
            detail.put("eventType", event.eventType());
            detail.put("studentId", event.studentId());
            detail.put("taskId", event.taskId());
            detail.put("occurredAt", event.occurredAt() == null ? null : event.occurredAt().toString());
            detail.put("traceId", event.traceId());
            detail.put("partition", partition);
            detail.put("offset", offset);
            detail.put("result", "CONSUMED");
            String json = objectMapper.writeValueAsString(detail);
            Long added = redis.execute(SAVE, List.of(EVENT_KEY_PREFIX + event.eventId(), RECENT_KEY,
                    STAT_PREFIX + "consumed"), json, String.valueOf(EVENT_TTL.toSeconds()),
                    String.valueOf(RECENT_LIMIT));
            if (added == null) {
                throw new IllegalStateException("未收到消费账本确认");
            }
            journal.finish(event.eventId());
            if (added == 0) {
                recordDuplicate();
            }
        } catch (Exception e) {
            throw new IllegalStateException("事件记账失败，暂不提交消费位点", e);
        }
    }

    /** 重复消息（Redis 单飞锁未拿到）计数 */
    public void recordDuplicate() {
        increment("duplicate");
    }

    /** 消费失败（重试/进死信前）计数 */
    public void recordFailed() {
        increment("failed");
    }

    /** 原子计数（Redis INCR，天生并发安全） */
    private void increment(String name) {
        try {
            redis.opsForValue().increment(STAT_PREFIX + name);
        } catch (RuntimeException e) {
            log.warn("Kafka事件计数写Redis失败: {} {}", name, e.getMessage());
        }
    }

    /** 计数器快照 */
    public Map<String, Long> stats() {
        Map<String, Long> result = new LinkedHashMap<>();
        for (String key : STAT_KEYS) {
            String raw = redis.opsForValue().get(STAT_PREFIX + key);
            long value = 0L;
            if (raw != null) {
                try {
                    value = Long.parseLong(raw);
                } catch (NumberFormatException ignored) {
                    value = 0L;
                }
            }
            result.put(key, value);
        }
        return result;
    }

    /** 最近消费事件（供 GET /api/admin/kafka/events 展示） */
    public List<Map<String, Object>> recentEvents() {
        List<String> raw = redis.opsForList().range(RECENT_KEY, 0, RECENT_LIMIT - 1);
        List<Map<String, Object>> result = new ArrayList<>();
        if (raw == null) {
            return result;
        }
        for (String json : raw) {
            try {
                result.add(objectMapper.readValue(json,
                        new TypeReference<Map<String, Object>>() {
                        }));
            } catch (Exception e) {
                log.warn("Kafka最近事件解析失败: {}", e.getMessage());
            }
        }
        return result;
    }

    /** Redis 侧 Kafka 相关键数量（演示 Redis key 设计用） */
    public long keyCount() {
        Set<String> keys = redis.keys("aies:kafka:*");
        return keys == null ? 0L : keys.size();
    }
}
