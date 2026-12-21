package com.aies.service;

import com.aies.dto.RecommendItemVO;
import com.aies.dto.RecommendResponse;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 规则推荐单测：场景可见性、理由码、零结果兜底与缓存命中。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RecommendServiceTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> valueOps;

    private RecommendService service() {
        RecommendService service = new RecommendService(jdbc, new QueryCacheService(redis, OBJECT_MAPPER),
                new RecommendationFeatures(jdbc, redis, OBJECT_MAPPER));
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "cacheTtlSeconds", 300L);
        ReflectionTestUtils.setField(service, "dueSoonHours", 48);
        when(redis.opsForValue()).thenReturn(valueOps);
        org.mockito.Mockito.lenient().when(valueOps.setIfAbsent(anyString(), anyString(),
                any(java.time.Duration.class))).thenReturn(true);
        return service;
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("学生待办：即将截止的未提交任务给出 DUE_SOON 与直接提交链接")
    void studentTodoMarksDueSoon() {
        login(9L, "STUDENT");
        when(jdbc.queryForList(anyString(), ArgumentMatchers.<Object>any(),
                ArgumentMatchers.<Object>any(), ArgumentMatchers.<Object>any()))
                .thenReturn(List.of(taskRow(12L, "任务A", LocalDateTime.now().plusHours(10))));

        RecommendResponse response = service().recommend("student_home", null, null, 5);

        assertEquals(1, response.items().size());
        RecommendItemVO item = response.items().get(0);
        assertEquals("task", item.objectType());
        assertEquals(12L, item.objectId());
        assertEquals("DUE_SOON", item.reasonCode());
        assertEquals("/tasks/12/submit", item.url());
        assertTrue(item.subtitle().startsWith("截止 "));
        assertFalse(response.cached());
    }

    @Test
    @DisplayName("学生待办对教师角色返回空（不跨角色串场景）")
    void studentTodoOnlyForStudents() {
        login(2L, "TEACHER");

        RecommendResponse response = service().recommend("student_home", null, null, 5);

        assertTrue(response.items().isEmpty());
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("相似任务：学生访问他班任务时静默返回空，不泄露任务存在性")
    void similarTasksRejectsOtherClassForStudent() {
        login(9L, "STUDENT");
        when(jdbc.queryForList(anyString(), eq(1L)))
                .thenReturn(List.of(taskScopeRow(1L, 2L, 5L, "PUBLISHED")));
        when(jdbc.queryForList(anyString(), eq(Long.class), any())).thenReturn(List.of(3L));

        RecommendResponse response = service().recommend("task_detail", 1L, null, 5);

        assertTrue(response.items().isEmpty());
    }

    @Test
    @DisplayName("搜索零结果兜底：标题命中时返回 RELATED，链接指向学生提交页")
    void searchFallbackReturnsRelatedTasks() {
        login(9L, "STUDENT");
        when(jdbc.queryForList(anyString(), eq(Long.class), any())).thenReturn(List.of(3L));
        when(jdbc.queryForList(anyString(), ArgumentMatchers.<Object>any(),
                ArgumentMatchers.<Object>any(), ArgumentMatchers.<Object>any()))
                .thenReturn(List.of(taskRow(7L, "学生信息管理模块", LocalDateTime.now().plusDays(9))));

        RecommendResponse response = service().recommend("search_empty", null, "信息管理", 5);

        assertEquals(1, response.items().size());
        assertEquals("RELATED", response.items().get(0).reasonCode());
        assertEquals("/tasks/7/submit", response.items().get(0).url());
    }

    @Test
    @DisplayName("缓存命中时不再查库，直接返回缓存结果")
    void cacheHitSkipsDatabase() throws Exception {
        login(9L, "STUDENT");
        String json = OBJECT_MAPPER.writeValueAsString(List.of(new RecommendItemVO(
                "task", 3L, "缓存任务", "截止 12-31 23:59", "/tasks/3/submit",
                "尚未提交，建议尽快完成", "NOT_SUBMITTED")));
        when(valueOps.get(anyString())).thenReturn(json);

        RecommendResponse response = service().recommend("student_home", null, null, 5);

        assertTrue(response.cached());
        assertEquals(1, response.items().size());
        assertEquals("缓存任务", response.items().get(0).title());
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("未知场景返回空推荐，不查库不查缓存")
    void unknownSceneReturnsEmpty() {
        login(1L, "ADMIN");

        RecommendResponse response = service().recommend("unknown_scene", null, null, 5);

        assertTrue(response.items().isEmpty());
        verifyNoInteractions(jdbc);
        verifyNoInteractions(valueOps);
    }

    @Test
    @DisplayName("计算异常时返回空推荐且不写缓存（避免瞬时故障固化成 5 分钟空结果）")
    void failedComputationIsNotCached() {
        login(9L, "STUDENT");
        when(jdbc.queryForList(anyString(), ArgumentMatchers.<Object>any(),
                ArgumentMatchers.<Object>any(), ArgumentMatchers.<Object>any()))
                .thenThrow(new RuntimeException("db down"));

        RecommendResponse response = service().recommend("student_home", null, null, 5);

        assertTrue(response.items().isEmpty());
        assertFalse(response.cached());
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("提交/取消后按用户前缀 SCAN 清理推荐缓存，不阻塞 Redis")
    void evictUserScansByUserPrefix() throws Exception {
        Cursor<String> cursor = mock(Cursor.class);
        when(cursor.hasNext()).thenReturn(true, true, false);
        when(cursor.next()).thenReturn("rec:rules:9:student_home:5", "rec:rules:9:task_detail:5:1");
        when(redis.scan(any(ScanOptions.class))).thenReturn(cursor);

        service().evictUser(9L);

        verify(redis).delete(List.of("rec:rules:9:student_home:5", "rec:rules:9:student_home:5:rebuild",
                "rec:rules:9:task_detail:5:1", "rec:rules:9:task_detail:5:1:rebuild"));
    }

    private static Map<String, Object> taskRow(long id, String title, LocalDateTime deadline) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("title", title);
        // MySQL Connector/J 8 对 DATETIME 直接返回 LocalDateTime（不是 Timestamp）
        row.put("deadline", deadline);
        return row;
    }

    private static Map<String, Object> taskScopeRow(long id, long teacherId, long classId,
                                                    String status) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("teacher_id", teacherId);
        row.put("class_id", classId);
        row.put("status", status);
        return row;
    }

    private static void login(long userId, String role) {
        LoginPrincipal principal = new LoginPrincipal(userId, "jti", "token", role,
                System.currentTimeMillis() + 60_000);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}
