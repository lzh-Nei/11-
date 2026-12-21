package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.entity.SysConfig;
import com.aies.mapper.SysConfigMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 不连接外部服务的故障、过期和事务检查。 */
class QueryCacheServiceTest {
    private static final TypeReference<Integer> TYPE = new TypeReference<>() { };
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final QueryCacheService cache = new QueryCacheService(redis, new ObjectMapper());

    @Test
    void jitterIsBoundedAndEmptyResultsExpireSooner() {
        var values = new HashSet<Long>();
        for (int i = 0; i < 200; i++) {
            long ttl = QueryCacheService.ttl(300, false);
            assertThat(ttl).isBetween(270L, 300L);
            assertThat(QueryCacheService.ttl(300, true)).isBetween(27L, 30L);
            values.add(ttl);
        }
        assertThat(values.size()).isGreaterThan(1);
        assertThat(QueryCacheService.ttl(0, true)).isOne();
    }

    @Test
    void outageDoesNotRepeatFailedBusinessQuery() {
        when(redis.opsForValue()).thenThrow(new IllegalStateException("offline"));
        var calls = new AtomicInteger();
        assertThatThrownBy(() -> cache.read("k", TYPE, () -> {
            calls.incrementAndGet();
            throw new IllegalArgumentException("query");
        }, i -> false, () -> 10)).isInstanceOf(IllegalArgumentException.class);
        assertThat(calls.get()).isOne();
        assertThat(cache.read("k", TYPE, () -> 9, i -> false, () -> 10).value()).isEqualTo(9);
        assertThat(cache.stats().get("loads").longValue()).isEqualTo(2);
    }

    @Test
    void overloadRejectsSeventhOutstandingLoadAndReleasesPermits() {
        when(redis.opsForValue()).thenThrow(new IllegalStateException("offline"));
        assertThatThrownBy(() -> nested(7)).isInstanceOf(BusinessException.class);
        assertThat(cache.stats().get("rejected").longValue()).isOne();
        assertThat(nested(6)).isEqualTo(1);
    }

    private int nested(int depth) {
        return cache.read("k" + depth, TYPE, () -> depth == 1 ? 1 : nested(depth - 1),
                i -> false, () -> 30L).value();
    }

    @Test
    void failedInvalidationIsRetriedAndDrained() {
        when(redis.delete(anyCollection())).thenThrow(new IllegalStateException("offline")).thenReturn(1L);
        cache.evictNow("catalog", false);
        assertThat(cache.stats().get("pending").longValue()).isOne();
        cache.retry();
        verify(redis, times(2)).delete(List.of("catalog", "catalog:rebuild"));
        assertThat(cache.stats().get("pending").longValue()).isZero();
        assertThat(cache.stats().get("retried").longValue()).isOne();
    }

    @Test
    void retriesAreBoundedWhenRedisStaysOffline() {
        when(redis.delete(anyCollection())).thenThrow(new IllegalStateException("offline"));
        cache.evictNow("catalog", false);
        for (int i = 0; i < 6; i++) {
            cache.retry();
        }
        assertThat(cache.stats().get("dropped").longValue()).isOne();
        assertThat(cache.stats().get("pending").longValue()).isZero();
        verify(redis, times(4)).delete(anyCollection());
    }

    @Test
    void commitEvictsButRollbackDoesNot() {
        for (boolean commit : List.of(false, true)) {
            TransactionSynchronizationManager.initSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                cache.invalidate("key", false);
                verify(redis, never()).delete(anyCollection());
                var callbacks = TransactionSynchronizationManager.getSynchronizations();
                assertThat(callbacks).hasSize(1);
                if (commit) {
                    callbacks.get(0).afterCommit();
                } else {
                    callbacks.get(0).afterCompletion(1);
                }
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
                TransactionSynchronizationManager.clear();
            }
        }
        verify(redis).delete(List.of("key", "key:rebuild"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void warmupHitsSharedSettingsAndAvoidsDatabase() {
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenReturn("10");
        var mapper = mock(SysConfigMapper.class);
        new SysConfigService(mapper, cache).warmup();
        verify(mapper, never()).selectById(anyString());
        assertThat(cache.stats().get("hits").longValue()).isEqualTo(2);
    }

    @Test
    void configStillUsesDatabaseDuringOutage() {
        when(redis.opsForValue()).thenThrow(new IllegalStateException("offline"));
        var mapper = mock(SysConfigMapper.class);
        var row = new SysConfig();
        row.setConfigValue("7");
        when(mapper.selectById(SysConfigService.KEY_REPORT_CACHE_TTL_MINUTES)).thenReturn(row);
        var service = new SysConfigService(mapper, cache);
        assertThat(service.getInt(SysConfigService.KEY_REPORT_CACHE_TTL_MINUTES, 10)).isEqualTo(7);
    }
}
