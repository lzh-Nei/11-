package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.common.RecommendCacheEvictEvent;
import com.aies.common.RoleCodes;
import com.aies.common.RecommendClassEvictEvent;
import com.aies.common.RoleCodes;
import com.aies.common.RedisKeys;
import com.aies.common.RoleCodes;
import com.aies.dto.RecommendItemVO;
import com.aies.common.RoleCodes;
import com.aies.dto.RecommendResponse;
import com.aies.common.RoleCodes;
import com.aies.security.LoginPrincipal;
import com.aies.common.RoleCodes;
import com.aies.security.PrincipalUtils;
import com.aies.common.RoleCodes;
import com.fasterxml.jackson.core.type.TypeReference;
import com.aies.common.RoleCodes;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.aies.common.RoleCodes;
import lombok.RequiredArgsConstructor;
import com.aies.common.RoleCodes;
import lombok.extern.slf4j.Slf4j;
import com.aies.common.RoleCodes;
import org.springframework.beans.factory.annotation.Value;
import com.aies.common.RoleCodes;
import org.springframework.data.redis.core.Cursor;
import com.aies.common.RoleCodes;
import org.springframework.data.redis.core.ScanOptions;
import com.aies.common.RoleCodes;
import org.springframework.data.redis.core.StringRedisTemplate;
import com.aies.common.RoleCodes;
import org.springframework.jdbc.core.JdbcTemplate;
import com.aies.common.RoleCodes;
import org.springframework.stereotype.Service;
import com.aies.common.RoleCodes;
import org.springframework.transaction.event.TransactionPhase;
import com.aies.common.RoleCodes;
import org.springframework.transaction.event.TransactionalEventListener;

import com.aies.common.RoleCodes;
import java.sql.Timestamp;
import com.aies.common.RoleCodes;
import java.time.Duration;
import com.aies.common.RoleCodes;
import java.time.LocalDateTime;
import com.aies.common.RoleCodes;
import java.time.format.DateTimeFormatter;
import com.aies.common.RoleCodes;
import java.util.ArrayList;
import com.aies.common.RoleCodes;
import java.util.List;
import com.aies.common.RoleCodes;
import java.util.Map;

/**
 * 规则推荐（阶段一）：学生待办、相似任务、搜索零结果兜底。
 *
 * <p>不依赖行为数据，全部由现有业务表实时计算，结果进 Redis 短缓存（TTL 可配）。
 * 可见性与检索同源：教师只看本人任务，学生只看本班已发布任务，管理员按班级/全量；
 * 每条结果必须携带可读 reason，空结果由前端整块隐藏。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendService {

    private static final String SCENE_STUDENT_HOME = "student_home";
    private static final String SCENE_TASK_DETAIL = "task_detail";
    private static final String SCENE_SEARCH_EMPTY = "search_empty";

    private static final String STATUS_PUBLISHED = "PUBLISHED";

    private static final int DEFAULT_LIMIT = 5;
    private static final int MAX_LIMIT = 10;
    private static final int MAX_KEYWORD = 64;
    /** 缓存失效 SCAN 批量，避免阻塞 Redis 单线程 */
    private static final int SCAN_BATCH = 200;

    private static final DateTimeFormatter DEADLINE_FORMAT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    @Value("${recommend.enabled:true}")
    private boolean enabled;

    @Value("${recommend.cache-ttl-seconds:300}")
    private long cacheTtlSeconds;

    @Value("${recommend.due-soon-hours:48}")
    private int dueSoonHours;

    /**
     * 按场景返回推荐项。
     *
     * @param scene    场景：student_home/task_detail/search_empty
     * @param objectId task_detail 场景的任务主键
     * @param q        search_empty 场景的原始搜索词
     * @param limit    条数上限（1~10）
     */
    public RecommendResponse recommend(String scene, Long objectId, String q, int limit) {
        String normalizedScene = scene == null ? "" : scene.trim();
        // 未知场景没有任何规则可算，直接返回，不占用 Redis/DB（前端据空列表整块隐藏）
        if (!enabled || !isKnownScene(normalizedScene)) {
            return empty(normalizedScene);
        }
        LoginPrincipal principal = PrincipalUtils.current();
        int size = clampLimit(limit);
        String cacheKey = RedisKeys.recommendCache(
                principal.userId(), normalizedScene, size, variantOf(normalizedScene, objectId, q));
        List<RecommendItemVO> cached = readCache(cacheKey);
        if (cached != null) {
            return new RecommendResponse(normalizedScene, LocalDateTime.now().toString(), true, cached);
        }
        List<RecommendItemVO> items;
        try {
            items = switch (normalizedScene) {
                case SCENE_STUDENT_HOME -> studentTodo(principal, size);
                case SCENE_TASK_DETAIL -> similarTasks(principal, objectId, size);
                case SCENE_SEARCH_EMPTY -> searchFallback(principal, q, size);
                default -> List.of();
            };
        } catch (RuntimeException ex) {
            // 计算失败不落缓存：否则一次瞬时故障会把空推荐固化 5 分钟
            log.warn("推荐计算失败，返回空推荐 scene={}: {}", normalizedScene, ex.getMessage());
            return new RecommendResponse(normalizedScene, LocalDateTime.now().toString(), false, List.of());
        }
        writeCache(cacheKey, items);
        return new RecommendResponse(normalizedScene, LocalDateTime.now().toString(), false, items);
    }

    // ------------------------------------------------------------------ 场景实现

    /** 学生待办：本班已发布、本人未提交且在截止前的任务，按截止时间升序 */
    private List<RecommendItemVO> studentTodo(LoginPrincipal principal, int limit) {
        if (!RoleCodes.STUDENT.equals(principal.role())) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT t.id, t.title, t.deadline
                FROM task t
                WHERE t.status = 'PUBLISHED' AND t.deadline > NOW()
                  AND t.class_id = (SELECT class_id FROM sys_user WHERE id = ?)
                  AND NOT EXISTS (SELECT 1 FROM submission s
                                  WHERE s.task_id = t.id AND s.student_id = ?
                                    AND (s.canceled = 0 OR s.canceled IS NULL))
                ORDER BY t.deadline ASC
                LIMIT ?
                """, principal.userId(), principal.userId(), limit);
        List<RecommendItemVO> items = new ArrayList<>(rows.size());
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> row : rows) {
            Long id = asLong(row.get("id"));
            LocalDateTime deadline = asDateTime(row.get("deadline"));
            boolean soon = deadline != null
                    && Duration.between(now, deadline).toHours() <= Math.max(dueSoonHours, 0);
            items.add(new RecommendItemVO("task", id, asString(row.get("title")),
                    deadlineText(deadline),
                    "/tasks/" + id + "/submit",
                    soon ? "即将截止，尚未提交" : "尚未提交，建议尽快完成",
                    soon ? "DUE_SOON" : "NOT_SUBMITTED"));
        }
        return items;
    }

    /** 相似任务：先校验当前任务可见性，再取同教师/同班的其他任务 */
    private List<RecommendItemVO> similarTasks(LoginPrincipal principal, Long objectId, int limit) {
        if (objectId == null || objectId <= 0) {
            return List.of();
        }
        List<Map<String, Object>> current = jdbc.queryForList("""
                SELECT t.id, t.teacher_id, t.class_id, t.status
                FROM task t WHERE t.id = ?
                """, objectId);
        if (current.isEmpty()) {
            return List.of();
        }
        Map<String, Object> task = current.get(0);
        Long teacherId = asLong(task.get("teacher_id"));
        Long classId = asLong(task.get("class_id"));
        String status = asString(task.get("status"));
        if (RoleCodes.STUDENT.equals(principal.role())) {
            Long myClass = classIdOf(principal.userId());
            if (!STATUS_PUBLISHED.equals(status) || myClass == null || !myClass.equals(classId)) {
                return List.of();
            }
            return toTaskItems(jdbc.queryForList("""
                    SELECT t.id, t.title, t.deadline
                    FROM task t
                    WHERE t.class_id = ? AND t.status = 'PUBLISHED' AND t.id <> ?
                    ORDER BY t.deadline ASC
                    LIMIT ?
                    """, classId, objectId, limit), "同班其他任务", "SAME_COURSE", true);
        }
        if (RoleCodes.TEACHER.equals(principal.role())) {
            if (teacherId == null || teacherId != principal.userId()) {
                return List.of();
            }
            return toTaskItems(jdbc.queryForList("""
                    SELECT t.id, t.title, t.deadline
                    FROM task t
                    WHERE t.teacher_id = ? AND t.id <> ?
                    ORDER BY t.publish_time DESC, t.id DESC
                    LIMIT ?
                    """, principal.userId(), objectId, limit), "我发布的其他任务", "SAME_TEACHER", false);
        }
        if (!RoleCodes.ADMIN.equals(principal.role())) {
            return List.of();
        }
        return toTaskItems(jdbc.queryForList("""
                SELECT t.id, t.title, t.deadline
                FROM task t
                WHERE t.class_id = ? AND t.id <> ?
                ORDER BY t.publish_time DESC, t.id DESC
                LIMIT ?
                """, classId, objectId, limit), "同班级任务", "SAME_COURSE", false);
    }

    /** 搜索零结果兜底：先按标题包含关键词召回，命中不足则回退到最近可做任务 */
    private List<RecommendItemVO> searchFallback(LoginPrincipal principal, String q, int limit) {
        String keyword = normalizeKeyword(q);
        if (RoleCodes.STUDENT.equals(principal.role())) {
            return fallbackForStudent(principal.userId(), keyword, limit);
        }
        if (RoleCodes.TEACHER.equals(principal.role())) {
            return fallbackForTeacher(principal.userId(), keyword, limit);
        }
        if (!RoleCodes.ADMIN.equals(principal.role())) {
            return List.of();
        }
        return toTaskItems(jdbc.queryForList("""
                SELECT t.id, t.title, t.deadline
                FROM task t
                ORDER BY t.publish_time DESC, t.id DESC
                LIMIT ?
                """, limit), "最近发布的任务", "FALLBACK", false);
    }

    private List<RecommendItemVO> fallbackForStudent(long userId, String keyword, int limit) {
        Long myClass = classIdOf(userId);
        if (myClass == null) {
            return List.of();
        }
        if (!keyword.isEmpty()) {
            List<RecommendItemVO> related = toTaskItems(jdbc.queryForList("""
                    SELECT t.id, t.title, t.deadline
                    FROM task t
                    WHERE t.class_id = ? AND t.status = 'PUBLISHED' AND t.deadline > NOW()
                      AND t.title LIKE ?
                    ORDER BY t.deadline ASC
                    LIMIT ?
                    """, myClass, likePattern(keyword), limit),
                    "标题相关的任务", "RELATED", true);
            if (!related.isEmpty()) {
                return related;
            }
        }
        return toTaskItems(jdbc.queryForList("""
                SELECT t.id, t.title, t.deadline
                FROM task t
                WHERE t.class_id = ? AND t.status = 'PUBLISHED' AND t.deadline > NOW()
                ORDER BY t.deadline ASC
                LIMIT ?
                """, myClass, limit), "最近可做的任务", "FALLBACK", true);
    }

    private List<RecommendItemVO> fallbackForTeacher(long userId, String keyword, int limit) {
        if (!keyword.isEmpty()) {
            List<RecommendItemVO> related = toTaskItems(jdbc.queryForList("""
                    SELECT t.id, t.title, t.deadline
                    FROM task t
                    WHERE t.teacher_id = ? AND t.title LIKE ?
                    ORDER BY t.publish_time DESC, t.id DESC
                    LIMIT ?
                    """, userId, likePattern(keyword), limit),
                    "标题相关的任务", "RELATED", false);
            if (!related.isEmpty()) {
                return related;
            }
        }
        return toTaskItems(jdbc.queryForList("""
                SELECT t.id, t.title, t.deadline
                FROM task t
                WHERE t.teacher_id = ?
                ORDER BY t.publish_time DESC, t.id DESC
                LIMIT ?
                """, userId, limit), "我最近发布的任务", "FALLBACK", false);
    }

    private static String normalizeKeyword(String q) {
        String keyword = q == null ? "" : q.trim();
        return keyword.length() > MAX_KEYWORD ? keyword.substring(0, MAX_KEYWORD) : keyword;
    }

    // ------------------------------------------------------------------ 装配与缓存

    private List<RecommendItemVO> toTaskItems(List<Map<String, Object>> rows, String reason,
                                              String reasonCode, boolean studentUrl) {
        List<RecommendItemVO> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Long id = asLong(row.get("id"));
            items.add(new RecommendItemVO("task", id, asString(row.get("title")),
                    deadlineText(asDateTime(row.get("deadline"))),
                    studentUrl ? "/tasks/" + id + "/submit" : "/tasks?focus=" + id,
                    reason, reasonCode));
        }
        return items;
    }

    private List<RecommendItemVO> readCache(String key) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return null;
            }
            return objectMapper.readValue(json, new TypeReference<List<RecommendItemVO>>() {
            });
        } catch (Exception ex) {
            return null;
        }
    }

    private void writeCache(String key, List<RecommendItemVO> items) {
        try {
            redis.opsForValue().set(key, objectMapper.writeValueAsString(items),
                    Duration.ofSeconds(Math.max(cacheTtlSeconds, 1)));
        } catch (Exception ex) {
            log.debug("推荐结果写缓存失败（忽略）: {}", ex.getMessage());
        }
    }

    /**
     * 学习侧数据变更（提交/取消）后整片失效该用户的推荐缓存。
     *
     * <p>AFTER_COMMIT 监听：事务回滚不失效，避免"删了缓存但数据没变"；
     * 监听内异常必须吞噬，靠 TTL 兜底，不允许反噬提交主流程。</p>
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onLearnerActivity(RecommendCacheEvictEvent event) {
        evictUser(event.userId());
    }

    /**
     * 任务发布后按班失效：该班学生的 student_home 缓存必须立刻作废，
     * 否则新任务最长要等一个 TTL 才会出现在"推荐待办"里。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onClassActivity(RecommendClassEvictEvent event) {
        List<Long> studentIds;
        try {
            studentIds = jdbc.queryForList("""
                    SELECT u.id FROM sys_user u
                    JOIN sys_user_role ur ON ur.user_id = u.id
                    JOIN sys_role r ON r.id = ur.role_id
                    WHERE u.class_id = ? AND r.role_code = 'STUDENT'
                    """, Long.class, event.classId());
        } catch (RuntimeException ex) {
            log.warn("推荐缓存按班失效查询失败（TTL 兜底收敛）: classId={} err={}",
                    event.classId(), ex.getMessage());
            return;
        }
        studentIds.forEach(this::evictUser);
    }

    /** 按用户前缀 SCAN 失效（禁用 KEYS），失败只记日志 */
    void evictUser(long userId) {
        String prefix = RedisKeys.recommendUserPrefix(userId);
        List<String> batch = new ArrayList<>(SCAN_BATCH);
        long removed = 0;
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions()
                .match(prefix + "*").count(SCAN_BATCH).build())) {
            while (cursor.hasNext()) {
                batch.add(cursor.next());
                if (batch.size() >= SCAN_BATCH) {
                    redis.delete(batch);
                    removed += batch.size();
                    batch.clear();
                }
            }
            if (!batch.isEmpty()) {
                redis.delete(batch);
                removed += batch.size();
            }
        } catch (RuntimeException ex) {
            log.warn("推荐缓存失效失败（TTL 兜底收敛）: userId={} err={}", userId, ex.getMessage());
            return;
        }
        if (removed > 0) {
            log.info("推荐缓存已失效: userId={} keys={}", userId, removed);
        }
    }

    private static boolean isKnownScene(String scene) {
        return SCENE_STUDENT_HOME.equals(scene)
                || SCENE_TASK_DETAIL.equals(scene)
                || SCENE_SEARCH_EMPTY.equals(scene);
    }

    private static String variantOf(String scene, Long objectId, String q) {
        if (SCENE_TASK_DETAIL.equals(scene) && objectId != null) {
            return String.valueOf(objectId);
        }
        if (SCENE_SEARCH_EMPTY.equals(scene) && q != null && !q.isBlank()) {
            return Integer.toHexString(q.trim().hashCode());
        }
        return null;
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

    private static String likePattern(String keyword) {
        String escaped = keyword.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private static int clampLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static Long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** MySQL Connector/J 8 对 DATETIME 默认返回 LocalDateTime，旧驱动返回 Timestamp，两者都要兼容 */
    private static LocalDateTime asDateTime(Object value) {
        if (value instanceof LocalDateTime dateTime) {
            return dateTime;
        }
        return value instanceof Timestamp timestamp ? timestamp.toLocalDateTime() : null;
    }

    private static String deadlineText(LocalDateTime deadline) {
        return deadline == null ? "截止时间未知" : "截止 " + deadline.format(DEADLINE_FORMAT);
    }

    private static RecommendResponse empty(String scene) {
        return new RecommendResponse(scene, LocalDateTime.now().toString(), false, List.of());
    }
}
