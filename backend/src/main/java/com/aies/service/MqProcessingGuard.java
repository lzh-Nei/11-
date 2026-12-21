package com.aies.service;

import com.aies.common.RedisKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * MQ 消费单飞锁：同一提交在锁有效期内只允许一个实例处理。
 *
 * <p>用于抑制“至少一次投递 + 超时补偿重投”叠加时的重复解析与重复 LLM 计费。
 * 锁随 TTL 自动释放；解锁前比对 token，避免误删其它实例重新获取的锁。
 * Redis 不可用时抛出异常，交由消费重试和补偿流程恢复。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MqProcessingGuard {

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    /** 获取锁：成功返回 token，未获取（已有实例处理中）返回 null */
    public String tryLock(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(RedisKeys.mqLock(key), token, ttl);
            return Boolean.TRUE.equals(acquired) ? token : null;
        } catch (RuntimeException e) {
            log.warn("MQ处理锁不可用，暂停本条处理: key={}", key);
            throw e;
        }
    }

    /** 打回会移除原件，必须在 Redis 可用且没有解析/评价工作时取得锁。 */
    public String tryLockStrict(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(RedisKeys.mqLock(key), token, ttl);
        return Boolean.TRUE.equals(acquired) ? token : null;
    }

    /** 释放锁（仅当 token 匹配） */
    public void unlock(String key, String token) {
        if (token == null) {
            return;
        }
        try {
            redisTemplate.execute(UNLOCK_SCRIPT, List.of(RedisKeys.mqLock(key)), token);
        } catch (RuntimeException e) {
            log.warn("MQ处理锁释放失败(TTL将自动过期): key={} err={}", key, e.getMessage());
        }
    }
}
