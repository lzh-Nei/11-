package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 仅用于可从数据库重建的查询。验证、限流、令牌和实际授权不经过此类。
 * @author Codex
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class QueryCacheService {
    private static final String LOCK = ":rebuild";
    private static final int BATCH = 200;
    private static final int WAIT_ROUNDS = 12;
    private static final int MAX_RETRIES = 3;
    private static final Duration LEASE = Duration.ofSeconds(15);
    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>(
            "if redis.call('get',KEYS[1])~=ARGV[1] then return 0 end "
                    + "redis.call('set',KEYS[2],ARGV[2],'EX',ARGV[3]); "
                    + "redis.call('del',KEYS[1]); return 1", Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1]) end return 0",
            Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final Semaphore permits = new Semaphore(6);
    private final ArrayBlockingQueue<Removal> pending = new ArrayBlockingQueue<>(1024);
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private final LongAdder loads = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAdder errors = new LongAdder();
    private final LongAdder retried = new LongAdder();
    private final LongAdder dropped = new LongAdder();

    public record Result<T>(T value, boolean hit) {
    }

    private record Removal(String key, boolean prefix, int attempt) {
    }

    /** 单实例进程累计值，锁等待期间的轮询不重复计入请求。 */
    public Map<String, Number> stats() {
        long h = hits.sum();
        long m = misses.sum();
        return Map.of("hits", h, "misses", m, "hitRate", h + m == 0 ? 0.0 : (double) h / (h + m),
                "loads", loads.sum(), "rejected", rejected.sum(), "errors", errors.sum(),
                "pending", pending.size(), "retried", retried.sum(), "dropped", dropped.sum());
    }

    /** 同键只允许持有租约者发布。Redis 不可达时限制本机并行回源。 */
    public <T> Result<T> read(String key, TypeReference<T> type, Supplier<T> loader,
                              Predicate<T> empty, LongSupplier seconds) {
        String token = UUID.randomUUID().toString();
        boolean owner = false;
        boolean counted = false;
        try {
            for (int i = 0; i < WAIT_ROUNDS; i++) {
                T value = lookup(key, type);
                if (value != null) {
                    if (!counted) {
                        hits.increment();
                    }
                    return new Result<>(value, true);
                }
                if (!counted) {
                    misses.increment();
                    counted = true;
                }
                owner = Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key + LOCK, token, LEASE));
                if (owner) {
                    break;
                }
                TimeUnit.MILLISECONDS.sleep(Math.min(100, 10L * (i + 1)));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw busy();
        } catch (RuntimeException ex) {
            errors.increment();
            if (!counted) {
                misses.increment();
            }
            return load(loader);
        }
        if (!owner) {
            T value;
            try {
                value = lookup(key, type);
            } catch (RuntimeException ex) {
                errors.increment();
                return load(loader);
            }
            if (value == null) {
                throw busy();
            }
            return new Result<>(value, true);
        }
        return rebuild(key, token, type, loader, empty, seconds);
    }

    private <T> T lookup(String key, TypeReference<T> type) {
        String raw = redis.opsForValue().get(key);
        if (raw == null) {
            return null;
        }
        try {
            return json.readValue(raw, type);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            errors.increment();
            return null;
        }
    }

    private <T> Result<T> rebuild(String key, String token, TypeReference<T> type, Supplier<T> loader,
                                  Predicate<T> empty, LongSupplier seconds) {
        boolean published = false;
        try {
            try {
                T cached = lookup(key, type);
                if (cached != null) {
                    return new Result<>(cached, true);
                }
            } catch (RuntimeException ex) {
                errors.increment();
                return load(loader);
            }
            Result<T> result = load(loader);
            try {
                long ttl = ttl(seconds.getAsLong(), empty.test(result.value()));
                Long written = redis.execute(PUBLISH, List.of(key + LOCK, key), token,
                        json.writeValueAsString(result.value()), Long.toString(ttl));
                published = Long.valueOf(1L).equals(written);
            } catch (Exception ex) {
                errors.increment();
                log.warn("查询缓存写入失败，返回数据库结果: {}", ex.getClass().getSimpleName());
            }
            return result;
        } finally {
            if (!published) {
                try {
                    redis.execute(RELEASE, List.of(key + LOCK), token);
                } catch (RuntimeException ex) {
                    errors.increment();
                }
            }
        }
    }

    static long ttl(long seconds, boolean empty) {
        long cap = Math.max(1, empty ? Math.min(30, seconds) : seconds);
        return cap - ThreadLocalRandom.current().nextLong(cap / 10 + 1);
    }

    private <T> Result<T> load(Supplier<T> loader) {
        if (!permits.tryAcquire()) {
            throw busy();
        }
        try {
            loads.increment();
            return new Result<>(loader.get(), false);
        } finally {
            permits.release();
        }
    }

    private BusinessException busy() {
        rejected.increment();
        return new BusinessException(ErrorCode.CODE_SEND_TOO_FREQUENT);
    }

    public void invalidate(String key, boolean prefix) {
        Removal removal = new Removal(key, prefix, 0);
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    remove(removal);
                }
            });
        } else {
            remove(removal);
        }
    }

    /** 已处于 AFTER_COMMIT 回调时直接调用，避免再次注册事务回调。 */
    public void evictNow(String key, boolean prefix) {
        remove(new Removal(key, prefix, 0));
    }

    private void remove(Removal r) {
        try {
            if (!r.prefix()) {
                redis.delete(List.of(r.key(), r.key() + LOCK));
                return;
            }
            List<String> batch = new ArrayList<>(BATCH);
            try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions()
                    .match(r.key() + "*").count(BATCH).build())) {
                while (cursor.hasNext()) {
                    String key = cursor.next();
                    String base = key.endsWith(LOCK) ? key.substring(0, key.length() - LOCK.length()) : key;
                    batch.add(base);
                    batch.add(base + LOCK);
                    if (batch.size() >= BATCH) {
                        redis.delete(List.copyOf(batch));
                        batch.clear();
                    }
                }
            }
            if (!batch.isEmpty()) {
                redis.delete(batch);
            }
        } catch (RuntimeException ex) {
            errors.increment();
            if (r.attempt() >= MAX_RETRIES || !pending.offer(new Removal(r.key(), r.prefix(), r.attempt() + 1))) {
                dropped.increment();
                log.warn("缓存失效补偿耗尽，等待 TTL 到期");
            }
        }
    }

    @Scheduled(fixedDelay = 10000)
    public void retry() {
        int limit = Math.min(16, pending.size());
        for (int i = 0; i < limit; i++) {
            Removal r = pending.poll();
            if (r != null) {
                retried.increment();
                remove(r);
            }
        }
    }
}
