package com.aies.service;

import com.aies.common.RedisKeys;
import com.aies.dto.BehaviorBatchRequest;
import com.aies.dto.BehaviorBatchResult;
import com.aies.dto.BehaviorEventRequest;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 行为埋点采集（阶段一推荐数据底座）。
 *
 * <p>设计要点：遥测不得影响业务——批量接口永远返回 200，校验不通过的事件丢弃计数；
 * 唯一键 (user_id, client_event_id) 保证重复上报幂等；单用户每分钟限流；
 * 只存"谁/什么场景/什么对象/做了什么"，正文、评语、分数、IP、UA 一律不采集。
 * 超过保留期（{@code behavior.retention-days}）的事件每日分批清理。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BehaviorEventService {
    private static final Set<String> RANK_EVENTS = Set.of("TASK_VIEW", "SEARCH", "SEARCH_CLICK", "RECOMMEND_CLICK");
    private static final String KEYWORD_TYPE = "keyword";

    private static final int MAX_KEYWORD = 64;
    private static final int MAX_CLIENT_ID = 64;
    private static final int MAX_EXTRA_BYTES = 512;
    private static final int MAX_DRIFT_HOURS = 24;
    private static final int PURGE_BATCH = 5000;
    private static final int PURGE_MAX_ROUNDS = 200;

    /** 场景标识规范：小写字母开头，允许数字与下划线（页面名同样适用） */
    private static final Pattern SCENE_TOKEN = Pattern.compile("[a-z][a-z0-9_]{0,31}");

    /** extra 白名单：只允许计数/位置类字段，杜绝正文与评分进入埋点（List 保证序列化键序稳定） */
    private static final List<String> EXTRA_KEYS =
            List.of("path", "resultCount", "tookMs", "position", "recommendScene");

    private static final String INSERT_SQL = """
            INSERT IGNORE INTO behavior_event
            (user_id, client_event_id, event_type, scene, object_type, object_id,
             keyword, class_id, extra, occur_time)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final Set<String> TASK_TYPES = Set.of("task");
    private static final Set<String> SEARCH_HIT_TYPES =
            Set.of("task", "submission", "evaluation", "user");
    private static final Set<String> NO_OBJECT = Set.of("none");

    /** 事件类型 → 合法场景/对象类型/必填项 */
    private static final Map<String, Rule> RULES = Map.ofEntries(
            Map.entry("PAGE_VIEW", new Rule(null, NO_OBJECT, false)),
            Map.entry("SEARCH", new Rule(Set.of("search"), Set.of("keyword"), false)),
            Map.entry("SEARCH_CLICK", new Rule(Set.of("search"), SEARCH_HIT_TYPES, true)),
            Map.entry("TASK_VIEW", new Rule(Set.of("task_detail", "student_home", "student_tasks"), TASK_TYPES, true)),
            Map.entry("SUBMISSION_VIEW", new Rule(Set.of("task_detail"),
                    Set.of("submission"), true)),
            Map.entry("EVALUATION_VIEW", new Rule(Set.of("evaluation"),
                    Set.of("evaluation"), true)),
            Map.entry("SUBMIT", new Rule(Set.of("task_detail"), TASK_TYPES, true)),
            Map.entry("RECOMMEND_IMPRESSION", new Rule(Set.of("recommend"), TASK_TYPES, true)),
            Map.entry("RECOMMEND_CLICK", new Rule(Set.of("recommend"), TASK_TYPES, true)));

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final BehaviorFeatureFlow flow;

    @Value("${behavior.enabled:true}")
    private boolean enabled;

    @Value("${behavior.sample-rate:1.0}")
    private double sampleRate;

    @Value("${behavior.max-batch:50}")
    private int maxBatch;

    @Value("${behavior.events-per-minute:120}")
    private int eventsPerMinute;

    @Value("${behavior.retention-days:90}")
    private int retentionDays;

    /**
     * 批量记录埋点事件。
     *
     * @return 写入/去重/丢弃条数与是否限流；任何异常都不向前端抛
     */
    public BehaviorBatchResult record(BehaviorBatchRequest request, LoginPrincipal principal) {
        String serverTime = LocalDateTime.now().toString();
        if (!enabled || request == null || request.events() == null || request.events().isEmpty()) {
            return new BehaviorBatchResult(0, 0, 0, false, serverTime);
        }
        if (sampledOut(principal.userId())) {
            return new BehaviorBatchResult(0, 0, 0, false, serverTime);
        }
        List<BehaviorEventRequest> events = request.events();
        int limit = Math.max(maxBatch, 1);
        int dropped = Math.max(0, events.size() - limit);
        List<BehaviorEventRequest> candidates =
                events.size() > limit ? events.subList(0, limit) : events;
        if (exceedLimit(principal.userId(), candidates.size())) {
            return new BehaviorBatchResult(0, 0, dropped, true, serverTime);
        }
        Long classId = classIdOf(principal.userId());
        List<Object[]> rows = new ArrayList<>(candidates.size());
        for (BehaviorEventRequest event : candidates) {
            Object[] row = toRow(event, principal.userId(), classId);
            if (row == null) {
                dropped++;
            } else {
                rows.add(row);
            }
        }
        if (rows.isEmpty()) {
            return new BehaviorBatchResult(0, 0, dropped, false, serverTime);
        }
        int accepted = insert(rows);
        if (accepted < 0) {
            return new BehaviorBatchResult(0, 0, dropped, false, serverTime, true);
        }
        if (accepted > 0) {
            boolean update = rows.stream().anyMatch(row -> RANK_EVENTS.contains(row[2]));
            try {
                flow.publish(new com.aies.model.BehaviorSignal(principal.userId(), update));
            } catch (RuntimeException ex) {
                log.warn("特征队列繁忙，已保存的行为将在后续重算时读取", ex);
            }
        }
        int duplicated = rows.size() - accepted;
        return new BehaviorBatchResult(Math.max(accepted, 0), duplicated, dropped, false, serverTime);
    }

    // ------------------------------------------------------------------ 校验与转换

    private Object[] toRow(BehaviorEventRequest event, long userId, Long classId) {
        if (event == null) {
            return null;
        }
        String type = trim(event.eventType());
        Rule rule = type == null ? null : RULES.get(type);
        if (rule == null) {
            return null;
        }
        String clientEventId = trim(event.clientEventId());
        if (clientEventId == null || clientEventId.length() > MAX_CLIENT_ID) {
            return null;
        }
        String scene = trim(event.scene());
        if (scene == null || !SCENE_TOKEN.matcher(scene).matches()) {
            return null;
        }
        if (rule.scenes() != null && !rule.scenes().contains(scene)) {
            return null;
        }
        String objectType = event.objectType() == null ? "none" : trim(event.objectType());
        if (objectType == null || !rule.objectTypes().contains(objectType)) {
            return null;
        }
        Long objectId = event.objectId();
        if (objectId != null && objectId <= 0) {
            return null;
        }
        if (rule.requireObjectId() && objectId == null) {
            return null;
        }
        if (!rule.requireObjectId()) {
            objectId = null;
        }
        String keyword = null;
        if (KEYWORD_TYPE.equals(objectType)) {
            keyword = trim(event.keyword());
            if (keyword == null) {
                return null;
            }
            if (keyword.length() > MAX_KEYWORD) {
                keyword = keyword.substring(0, MAX_KEYWORD);
            }
        }
        LocalDateTime occurTime = parseOccurTime(event.occurTime());
        if (occurTime == null
                || Math.abs(Duration.between(occurTime, LocalDateTime.now()).toHours())
                > MAX_DRIFT_HOURS) {
            return null;
        }
        return new Object[]{userId, clientEventId, type, scene, objectType, objectId,
                keyword, classId, toExtraJson(event.extra()), occurTime};
    }

    /** extra 只保留白名单键；序列化后超 512 字节整体丢弃扩展，不影响主事件 */
    private String toExtraJson(Map<String, Object> extra) {
        if (extra == null || extra.isEmpty()) {
            return null;
        }
        Map<String, Object> filtered = new LinkedHashMap<>();
        for (String key : EXTRA_KEYS) {
            Object value = extra.get(key);
            if (value != null) {
                filtered.put(key, value);
            }
        }
        if (filtered.isEmpty()) {
            return null;
        }
        try {
            String json = objectMapper.writeValueAsString(filtered);
            return json.getBytes(StandardCharsets.UTF_8).length > MAX_EXTRA_BYTES ? null : json;
        } catch (RuntimeException | JsonProcessingException ex) {
            return null;
        }
    }

    private static LocalDateTime parseOccurTime(String value) {
        String text = trim(value);
        if (text == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private int insert(List<Object[]> rows) {
        try {
            int[] result = jdbc.batchUpdate(INSERT_SQL, rows);
            int accepted = 0;
            for (int value : result) {
                if (value > 0 || value == java.sql.Statement.SUCCESS_NO_INFO) {
                    accepted++;
                }
            }
            return accepted;
        } catch (RuntimeException ex) {
            log.warn("埋点批量写入失败（忽略，不影响业务）: {}", ex.getMessage());
            return -1;
        }
    }

    private boolean exceedLimit(long userId, int count) {
        try {
            String key = RedisKeys.behaviorLimit(userId);
            Long total = redis.opsForValue().increment(key, count);
            if (total != null && total == count) {
                redis.expire(key, Duration.ofMinutes(1));
            }
            return total != null && total > eventsPerMinute;
        } catch (RuntimeException ex) {
            // Redis 不可用时不阻断埋点（限流属增强能力）
            return false;
        }
    }

    private boolean sampledOut(long userId) {
        if (sampleRate >= 1.0) {
            return false;
        }
        if (sampleRate <= 0.0) {
            return true;
        }
        return Math.floorMod(Long.hashCode(userId), 100) >= (int) Math.round(sampleRate * 100);
    }

    private Long classIdOf(long userId) {
        try {
            List<Long> values = jdbc.queryForList(
                    "SELECT class_id FROM sys_user WHERE id = ?", Long.class, userId);
            return values.isEmpty() ? null : values.get(0);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }

    /** 保留期清理：分批删除，避免长事务锁表；关闭条件 retention-days<=0 */
    @Scheduled(cron = "${behavior.retention-cron:0 40 3 * * *}")
    public void purgeExpired() {
        if (retentionDays <= 0) {
            return;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusDays(retentionDays);
        int total = 0;
        try {
            for (int round = 0; round < PURGE_MAX_ROUNDS; round++) {
                int deleted = jdbc.update(
                        "DELETE FROM behavior_event WHERE create_time < ? LIMIT " + PURGE_BATCH,
                        cutoff);
                total += deleted;
                if (deleted < PURGE_BATCH) {
                    break;
                }
            }
            log.info("行为埋点保留期清理完成: 删除 {} 条（早于 {}，保留 {} 天）",
                    total, cutoff, retentionDays);
        } catch (RuntimeException ex) {
            log.warn("行为埋点保留期清理失败（不影响业务）: {}", ex.getMessage());
        }
    }

    /**
     * 事件校验规则。
     *
     * @param scenes         合法场景集合，null 表示任意合法场景标识（页面浏览）
     * @param objectTypes    合法对象类型集合
     * @param requireObjectId 是否必须携带对象主键
     */
    private record Rule(Set<String> scenes, Set<String> objectTypes, boolean requireObjectId) {
    }
}
