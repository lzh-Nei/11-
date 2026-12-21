package com.aies.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 验证目录缓存不可用时，角色管理从业务表读取。 */
public final class CacheFixture {
    private CacheFixture() {
    }

    public static QueryCacheService create() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new IllegalStateException("test: cache offline"));
        return new QueryCacheService(redis, new ObjectMapper());
    }
}
