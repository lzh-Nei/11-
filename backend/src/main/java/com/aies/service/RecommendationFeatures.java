package com.aies.service;

import com.aies.dto.RecommendItemVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 从已落库的去重事件重算特征。只重排通过原业务权限过滤的任务。
 * @author Codex
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RecommendationFeatures {
    public static final String CHANNEL = "aies:recommend:changed";
    static final String HOT = "aies:feature:hot";
    private static final String PREFIX = "aies:feature:user:";
    private static final String URGENT = "DUE_SOON";
    private static final String HOT_LEASE = HOT + ":lease";
    private static final String LEASE_VALUE = "1";
    private static final Duration LEASE_DURATION = Duration.ofSeconds(50);
    private static final int MIN_RANK_SIZE = 2;
    private static final int WINDOW_HOURS = 24;
    private static final double MAX_INTEREST = 20;
    private static final DefaultRedisScript<Long> STORE = new DefaultRedisScript<>(
            "local old=redis.call('get',KEYS[1]); "
                    + "if old and tonumber(old)>tonumber(ARGV[1]) then return 0 end "
                    + "redis.call('set',KEYS[1],ARGV[1],'EX',600); "
                    + "redis.call('set',KEYS[2],ARGV[2],'EX',600); return 1", Long.class);

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public record Profile(long version, int activity, int views, int searches, int impressions,
                          int clicks, double ctr, Map<Long, Integer> interests, Map<String, Integer> words) {
    }

    static Profile aggregate(List<Map<String, Object>> rows) {
        Map<Long, Integer> interests = new HashMap<>(32);
        Map<String, Integer> words = new HashMap<>(16);
        int views = 0;
        int searches = 0;
        int clicks = 0;
        int impressions = 0;
        long version = 0;
        for (var row : rows) {
            version = Math.max(version, ((Number) row.get("id")).longValue());
            String type = (String) row.get("event_type");
            if ("SEARCH".equals(type) && row.get("keyword") instanceof String keyword) {
                searches++;
                words.merge(keyword.toLowerCase(Locale.ROOT), 1, Integer::sum);
            }
            if (!"task".equals(row.get("object_type")) || !(row.get("object_id") instanceof Number task)) {
                continue;
            }
            int weight = switch (type) {
                case "RECOMMEND_CLICK" -> { clicks++; yield 5; }
                case "SEARCH_CLICK" -> 4;
                case "TASK_VIEW" -> { views++; yield 2; }
                case "RECOMMEND_IMPRESSION" -> { impressions++; yield 0; }
                default -> 0;
            };
            if (weight > 0) {
                interests.merge(task.longValue(), weight, Integer::sum);
            }
        }
        return new Profile(version, rows.size(), views, searches, impressions, clicks,
                impressions == 0 ? 0.0 : (double) clicks / impressions, interests, words);
    }

    Profile compute(long userId) {
        var rows = jdbc.queryForList("""
                SELECT id,event_type,object_type,object_id,keyword FROM behavior_event
                WHERE user_id=? AND create_time>=? ORDER BY create_time DESC,id DESC LIMIT 500
                """, userId, Timestamp.valueOf(LocalDateTime.now().minusHours(WINDOW_HOURS)));
        return aggregate(rows);
    }

    Profile refresh(long userId) {
        Profile profile = compute(userId);
        String key = PREFIX + userId;
        try {
            redis.execute(STORE, List.of(key + ":version", key),
                    Long.toString(profile.version()), mapper.writeValueAsString(profile));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
        return profile;
    }

    /** 热度取最近一天的任务交互，每位用户每项任务最多贡献一次。 */
    @Scheduled(initialDelay = 20000, fixedDelay = 60000)
    public void updatePopularity() {
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(HOT_LEASE, LEASE_VALUE, LEASE_DURATION))) {
            return;
        }
        var rows = jdbc.queryForList("""
                SELECT object_id,COUNT(DISTINCT user_id) AS heat FROM behavior_event
                WHERE create_time>=? AND object_type='task' AND object_id IS NOT NULL
                  AND event_type IN ('TASK_VIEW','SEARCH_CLICK','RECOMMEND_CLICK')
                GROUP BY object_id ORDER BY heat DESC,object_id LIMIT 100
                """, Timestamp.valueOf(LocalDateTime.now().minusHours(WINDOW_HOURS)));
        if (rows.isEmpty()) {
            redis.delete(HOT);
            return;
        }
        List<String> args = new ArrayList<>();
        for (var row : rows) {
            args.add(row.get("heat").toString());
            args.add(row.get("object_id").toString());
        }
        redis.execute(new DefaultRedisScript<>(
                "redis.call('del',KEYS[1]); redis.call('zadd',KEYS[1],unpack(ARGV)); "
                        + "return redis.call('expire',KEYS[1],180)", Long.class), List.of(HOT), args.toArray());
    }

    private Profile current(long userId) {
        String raw = redis.opsForValue().get(PREFIX + userId);
        if (raw == null) {
            return refresh(userId);
        }
        try {
            return mapper.readValue(raw, Profile.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return refresh(userId);
        }
    }

    /** 用户只能查看自己的聚合计数，不返回搜索词或任务编号。 */
    public Map<String, Number> summary(long userId) {
        Profile p;
        try {
            p = current(userId);
        } catch (Exception ex) {
            p = compute(userId);
        }
        return Map.of("activity", p.activity(), "views", p.views(), "searches", p.searches(),
                "impressions", p.impressions(), "clicks", p.clicks(), "ctr", p.ctr());
    }

    public List<RecommendItemVO> rank(long userId, List<RecommendItemVO> candidates, int limit) {
        if (candidates.size() < MIN_RANK_SIZE) {
            return candidates;
        }
        try {
            Profile profile = current(userId);
            Map<String, Double> heat = new HashMap<>(144);
            var top = redis.opsForZSet().reverseRangeWithScores(HOT, 0, 99);
            if (top != null) {
                top.forEach(entry -> heat.put(entry.getValue(), entry.getScore()));
            }
            return order(candidates, profile, heat, limit);
        } catch (Exception ex) {
            log.warn("特征读取失败，保持原推荐顺序: {}", ex.getClass().getSimpleName());
            return candidates.stream().limit(limit).toList();
        }
    }

    static List<RecommendItemVO> order(List<RecommendItemVO> items, Profile profile,
                                        Map<String, Double> heat, int limit) {
        Map<Long, Double> scores = new HashMap<>(items.size() * 2);
        for (var item : items) {
            String title = item.title().toLowerCase(Locale.ROOT);
            int match = profile.words().entrySet().stream().filter(e -> title.contains(e.getKey()))
                    .mapToInt(Map.Entry::getValue).sum();
            double personal = Math.min(MAX_INTEREST, profile.interests().getOrDefault(item.objectId(), 0) + match * 3);
            double popular = Math.min(1.5, Math.log1p(heat.getOrDefault(item.objectId().toString(), 0.0)) / 2);
            scores.put(item.objectId(), personal + popular);
        }
        return items.stream().sorted(Comparator
                .comparing((RecommendItemVO item) -> !URGENT.equals(item.reasonCode()))
                .thenComparingDouble(item -> -scores.get(item.objectId())))
                .limit(limit).toList();
    }
}
