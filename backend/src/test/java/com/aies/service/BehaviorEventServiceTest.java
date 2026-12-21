package com.aies.service;

import com.aies.dto.BehaviorBatchRequest;
import com.aies.dto.BehaviorBatchResult;
import com.aies.dto.BehaviorEventRequest;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 行为埋点单测：白名单校验、关键词截断、幂等计数、关闭开关与限流。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BehaviorEventServiceTest {

    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> valueOps;

    @Mock
    private BehaviorFeatureFlow flow;

    @Test
    void studentTasksPublishesOnceAndIgnoresDuplicate() {
        var svc = service();
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1}, new int[]{0});
        var batch = new BehaviorBatchRequest(List.of(event("TASK_VIEW", "student_tasks", "task", 5L, null)));
        assertEquals(1, svc.record(batch, principal()).accepted());
        assertEquals(1, svc.record(batch, principal()).duplicated());
        verify(flow).publish(new com.aies.model.BehaviorSignal(9L, true));
    }

    private final ObjectMapper objectMapper = new ObjectMapper();

    private BehaviorEventService service() {
        BehaviorEventService service = new BehaviorEventService(jdbc, redis, objectMapper, flow);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "sampleRate", 1.0);
        ReflectionTestUtils.setField(service, "maxBatch", 50);
        ReflectionTestUtils.setField(service, "eventsPerMinute", 120);
        ReflectionTestUtils.setField(service, "retentionDays", 90);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(jdbc.queryForList(anyString(), eq(Long.class), any())).thenReturn(List.of(3L));
        return service;
    }

    @Test
    @DisplayName("合法事件写入并携带班级快照")
    @SuppressWarnings("unchecked")
    void validEventsAreInsertedWithClassSnapshot() {
        BehaviorEventService service = service();
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1, 1});

        BehaviorBatchResult result = service.record(new BehaviorBatchRequest(List.of(
                event("TASK_VIEW", "task_detail", "task", 5L, null),
                event("SEARCH", "search", "keyword", null, "任务"))), principal());

        assertEquals(2, result.accepted());
        assertEquals(0, result.dropped());
        assertFalse(result.throttled());
        ArgumentCaptor<List<Object[]>> captor = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(anyString(), captor.capture());
        assertEquals(3L, captor.getValue().get(0)[7]);
    }

    @Test
    @DisplayName("非法事件类型/场景组合被丢弃，只写合法事件")
    void whitelistViolationsAreDropped() {
        BehaviorEventService service = service();
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1});

        BehaviorBatchResult result = service.record(new BehaviorBatchRequest(List.of(
                event("HACK_EVENT", "search", "task", 1L, null),
                event("SEARCH", "task_detail", "keyword", null, "x"),
                event("RECOMMEND_CLOSE", "recommend", "none", null, null),
                event("PAGE_VIEW", "student_home", "none", null, null))), principal());

        assertEquals(1, result.accepted());
        assertEquals(3, result.dropped());
    }

    @Test
    @DisplayName("搜索词超过 64 字符按 64 截断入库")
    @SuppressWarnings("unchecked")
    void longKeywordIsTruncated() {
        BehaviorEventService service = service();
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1});

        service.record(new BehaviorBatchRequest(List.of(
                event("SEARCH", "search", "keyword", null, "x".repeat(80)))), principal());

        ArgumentCaptor<List<Object[]>> captor = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(anyString(), captor.capture());
        String keyword = (String) captor.getValue().get(0)[6];
        assertEquals(64, keyword.length());
    }

    @Test
    @DisplayName("幂等键重复时计入 duplicated 而不是报错")
    void duplicateEventIsCounted() {
        BehaviorEventService service = service();
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{0});

        BehaviorBatchResult result = service.record(new BehaviorBatchRequest(List.of(
                event("TASK_VIEW", "task_detail", "task", 5L, null))), principal());

        assertEquals(0, result.accepted());
        assertEquals(1, result.duplicated());
    }

    @Test
    @DisplayName("时间漂移超过 24 小时的事件被丢弃")
    void driftedOccurTimeIsDropped() {
        BehaviorEventRequest event = new BehaviorEventRequest(UUID.randomUUID().toString(),
                "TASK_VIEW", "task_detail", "task", 5L, null,
                LocalDateTime.now().minusDays(2).toString(), Map.of());

        BehaviorBatchResult result = service().record(
                new BehaviorBatchRequest(List.of(event)), principal());

        assertEquals(0, result.accepted());
        assertEquals(1, result.dropped());
    }

    @Test
    @DisplayName("开关关闭时不写库")
    void disabledSkipsDatabase() {
        BehaviorEventService service = service();
        ReflectionTestUtils.setField(service, "enabled", false);

        BehaviorBatchResult result = service.record(new BehaviorBatchRequest(List.of(
                event("TASK_VIEW", "task_detail", "task", 5L, null))), principal());

        assertEquals(0, result.accepted());
        verify(jdbc, never()).batchUpdate(anyString(), anyList());
    }

    @Test
    @DisplayName("超过每分钟上限时整批丢弃并标记 throttled")
    void overLimitIsThrottled() {
        BehaviorEventService service = service();
        when(valueOps.increment(anyString(), anyLong())).thenReturn(500L);

        BehaviorBatchResult result = service.record(new BehaviorBatchRequest(List.of(
                event("TASK_VIEW", "task_detail", "task", 5L, null))), principal());

        assertTrue(result.throttled());
        assertEquals(0, result.accepted());
        verify(jdbc, never()).batchUpdate(anyString(), anyList());
    }

    @Test
    @DisplayName("extra 仅保留白名单键，正文类字段不进入埋点")
    @SuppressWarnings("unchecked")
    void extraKeepsWhitelistOnly() {
        BehaviorEventService service = service();
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1});
        BehaviorEventRequest event = new BehaviorEventRequest(UUID.randomUUID().toString(),
                "RECOMMEND_CLICK", "recommend", "task", 5L, null,
                LocalDateTime.now().toString(),
                Map.of("position", 2, "recommendScene", "student_home", "comment", "评语正文"));

        service.record(new BehaviorBatchRequest(List.of(event)), principal());

        ArgumentCaptor<List<Object[]>> captor = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(anyString(), captor.capture());
        String extra = (String) captor.getValue().get(0)[8];
        assertTrue(extra.contains("position"));
        assertTrue(extra.contains("recommendScene"));
        assertFalse(extra.contains("comment"));
        assertFalse(extra.contains("评语正文"));
    }

    @Test
    @DisplayName("extra 序列化超 512 字节时整体丢弃扩展字段，主事件仍写入")
    @SuppressWarnings("unchecked")
    void oversizedExtraIsDropped() {
        BehaviorEventService service = service();
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1});
        BehaviorEventRequest event = new BehaviorEventRequest(UUID.randomUUID().toString(),
                "PAGE_VIEW", "student_home", "none", null, null,
                LocalDateTime.now().toString(), Map.of("path", "评测".repeat(200)));

        BehaviorBatchResult result = service.record(
                new BehaviorBatchRequest(List.of(event)), principal());

        assertEquals(1, result.accepted());
        ArgumentCaptor<List<Object[]>> captor = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(anyString(), captor.capture());
        assertNull(captor.getValue().get(0)[8]);
    }

    private static BehaviorEventRequest event(String type, String scene, String objectType,
                                             Long objectId, String keyword) {
        return new BehaviorEventRequest(UUID.randomUUID().toString(), type, scene, objectType,
                objectId, keyword, LocalDateTime.now().toString(), Map.of());
    }

    private static LoginPrincipal principal() {
        return new LoginPrincipal(9L, "jti", "token", "STUDENT",
                System.currentTimeMillis() + 60_000);
    }
}
