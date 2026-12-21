package com.aies.service;

import cn.hutool.captcha.CaptchaUtil;
import cn.hutool.captcha.LineCaptcha;
import com.aies.common.BusinessException;
import com.aies.common.RateLimiter;
import com.aies.common.RedisKeys;
import com.aies.config.AuthProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** 显式运行的原项目 Redis 集成检查。所有测试键均自动过期。 */
class RedisCacheIT {
    private static final TypeReference<List<Integer>> TYPE = new TypeReference<>() { };
    private static final String PREFIX = "aies:verify:" + UUID.randomUUID() + ":";
    private static final LettuceConnectionFactory FIRST = new LettuceConnectionFactory("127.0.0.1", 6380);
    private static final LettuceConnectionFactory SECOND = new LettuceConnectionFactory("127.0.0.1", 6380);
    private static StringRedisTemplate first;
    private static StringRedisTemplate second;
    private static QueryCacheService a;
    private static QueryCacheService b;

    @BeforeAll
    static void start() {
        FIRST.afterPropertiesSet();
        SECOND.afterPropertiesSet();
        first = new StringRedisTemplate(FIRST);
        second = new StringRedisTemplate(SECOND);
        a = new QueryCacheService(first, new ObjectMapper());
        b = new QueryCacheService(second, new ObjectMapper());
    }

    @AfterAll
    static void close() {
        FIRST.destroy();
        SECOND.destroy();
    }

    @Test
    void behaviorRecomputesAndReordersAcrossClients() {
        var db = RecommendationFeaturesTest.fixture();
        try {
            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(db);
            var writer = new RecommendationFeatures(jdbc, featureTemplate(FIRST), new ObjectMapper());
            var reader = new RecommendationFeatures(jdbc, featureTemplate(SECOND), new ObjectMapper());
            var items = List.of(RecommendationFeaturesTest.item(41L, "A", "RELATED"),
                    RecommendationFeaturesTest.item(42L, "B", "RELATED"));
            writer.updatePopularity();
            assertThat(first.opsForZSet().score(PREFIX + RecommendationFeatures.HOT, "42")).isEqualTo(1.0);
            assertThat(reader.rank(7L, items, 1)).containsExactly(items.get(1));
            jdbc.execute("INSERT INTO behavior_event(id,user_id,event_type,object_type,object_id) VALUES "
                    + "(8,7,'RECOMMEND_CLICK','task',41),(9,7,'RECOMMEND_CLICK','task',41)");
            writer.refresh(7L);
            writer.refresh(7L);
            var profile = new ObjectMapper().readValue(first.opsForValue().get(PREFIX + "aies:feature:user:7"),
                    RecommendationFeatures.Profile.class);
            assertThat(profile.interests().get(41L)).isEqualTo(10);
            assertThat(reader.rank(7L, items, 1)).containsExactly(items.get(0));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new AssertionError(ex);
        } finally {
            db.destroy();
        }
    }

    private StringRedisTemplate featureTemplate(LettuceConnectionFactory connection) {
        var template = new StringRedisTemplate(connection);
        template.setKeySerializer(new org.springframework.data.redis.serializer.StringRedisSerializer() {
            @Override
            public byte[] serialize(String key) {
                return super.serialize(PREFIX + key);
            }
        });
        return template;
    }

    @Test
    void sharedCaptchaConsumedOnce() {
        var limiter = mock(RateLimiter.class);
        when(limiter.tryAcquire(anyString(), anyInt(), anyInt())).thenReturn(true);
        var props = new AuthProperties();
        var producer = new CaptchaService(first, props, limiter);
        var consumer = new CaptchaService(second, props, limiter);
        var image = mock(LineCaptcha.class);
        String answer = UUID.randomUUID().toString();
        when(image.getCode()).thenReturn(answer);
        String id;
        try (var util = mockStatic(CaptchaUtil.class)) {
            util.when(() -> CaptchaUtil.createLineCaptcha(120, 40, 4, 20)).thenReturn(image);
            id = producer.generate("integration-test").captchaId();
        }
        assertThat(second.getExpire(RedisKeys.captcha(id))).isBetween(1L, 60L);
        consumer.verify(id, answer);
        assertThatThrownBy(() -> producer.verify(id, answer)).isInstanceOf(BusinessException.class);
    }

    @Test
    void concurrentMissOnlyLoadsOnce() throws Exception {
        String key = PREFIX + "hot";
        var count = new AtomicInteger();
        var start = new CountDownLatch(1);
        List<CompletableFuture<List<Integer>>> futures = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            var instance = i % 2 == 0 ? a : b;
            futures.add(CompletableFuture.supplyAsync(() -> {
                await(start);
                return instance.read(key, TYPE, () -> {
                    count.incrementAndGet();
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(120));
                    return List.of(7);
                }, List::isEmpty, () -> 60L).value();
            }));
        }
        start.countDown();
        for (var future : futures) {
            assertThat(future.get(10, TimeUnit.SECONDS)).containsExactly(7);
        }
        assertThat(count.get()).isOne();
        assertThat(second.getExpire(key)).isBetween(52L, 60L);
        assertThat(first.hasKey(key + ":rebuild")).isFalse();
    }

    @Test
    void emptyResultIsSharedAndShortLived() {
        String key = PREFIX + "empty";
        a.read(key, TYPE, List::of, List::isEmpty, () -> 300L);
        assertThat(second.getExpire(key)).isBetween(25L, 30L);
        var result = b.read(key, TYPE, () -> List.of(1), List::isEmpty, () -> 300L);
        assertThat(result.hit()).isTrue();
        assertThat(result.value()).isEmpty();
    }

    @Test
    void invalidationFencesOutOldLoader() {
        String key = PREFIX + "race";
        a.read(key, TYPE, () -> {
            b.evictNow(key, false);
            b.read(key, TYPE, () -> List.of(2), List::isEmpty, () -> 60L);
            return List.of(1);
        }, List::isEmpty, () -> 60L);
        assertThat(first.opsForValue().get(key)).isEqualTo("[2]");
    }

    @Test
    void loaderFailureDoesNotPoisonCache() {
        String key = PREFIX + "error";
        assertThatThrownBy(() -> a.read(key, TYPE, () -> {
            throw new IllegalStateException("db");
        }, List::isEmpty, () -> 60L)).isInstanceOf(IllegalStateException.class);
        assertThat(first.hasKey(key)).isFalse();
        assertThat(first.hasKey(key + ":rebuild")).isFalse();
    }

    private static void await(CountDownLatch start) {
        try {
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timeout");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
