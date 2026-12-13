package com.aies.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import java.lang.reflect.Field;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 索引同步单测：全量重建入口、删除检测单次 UNION 查询、失败不回退水位、文档字段收敛。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SearchIndexSyncServiceTest {

    @Mock
    private EsSearchGateway gateway;
    @Mock
    private JdbcTemplate jdbc;

    private final SearchProperties properties = new SearchProperties();
    private final ObjectMapper objectMapper = new ObjectMapper();

    private SearchIndexSyncService service() {
        return new SearchIndexSyncService(properties, gateway, jdbc, objectMapper);
    }

    @Test
    @DisplayName("水位为 EPOCH 时定时任务先做全量重建")
    void firstCycleRebuildsIndex() throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
        SearchIndexSyncService service = service();

        service.incrementalSync();

        verify(gateway).deleteAll();
        assertNotEquals(Instant.EPOCH, watermarkOf(service));
    }

    @Test
    @DisplayName("删除检测只发一次 UNION 查询并移除库内已删除文档")
    void removeDeletedUsesSingleUnionQuery() throws Exception {
        SearchIndexSyncService service = service();
        setField(service, "watermark", Instant.parse("2026-01-01T00:00:00Z"));
        Set<String> known = knownIdsOf(service);
        known.add("task:1");
        known.add("task:99");
        when(jdbc.query(anyString(), any(RowMapper.class), any(Timestamp.class)))
                .thenReturn(List.of());
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString("entity_type")).thenReturn("task");
            when(rs.getLong("id")).thenReturn(1L);
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class));

        service.incrementalSync();

        verify(jdbc, times(1)).query(anyString(), any(RowCallbackHandler.class));
        verify(gateway).delete("task:99");
        verify(gateway, never()).delete("task:1");
        assertFalse(known.contains("task:99"));
        assertTrue(known.contains("task:1"));
    }

    @Test
    @DisplayName("单轮同步失败不推进水位，下一轮可重试")
    void failureKeepsWatermark() {
        SearchIndexSyncService service = service();
        Instant watermark = Instant.parse("2026-01-01T00:00:00Z");
        setField(service, "watermark", watermark);
        doThrow(new IllegalStateException("db down"))
                .when(jdbc).query(anyString(), any(RowMapper.class), any(Timestamp.class));

        assertDoesNotThrow(service::incrementalSync);

        assertEquals(watermark, watermarkOf(service));
    }

    @Test
    @DisplayName("索引文档只保留检索与可见性字段（无 meta/updatedAt）")
    void documentsCarryOnlySearchAndFilterFields() throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            @SuppressWarnings("unchecked")
            RowMapper<SearchHit> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rowOf(sql), 0));
        });

        service().incrementalSync();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JsonNode>> captor = ArgumentCaptor.forClass(List.class);
        verify(gateway).bulk(captor.capture());
        List<JsonNode> documents = captor.getValue();
        assertEquals(4, documents.size());
        for (JsonNode document : documents) {
            assertFalse(document.has("meta"));
            assertFalse(document.has("updatedAt"));
            assertTrue(document.has("uid"));
            assertTrue(document.has("entityType"));
        }
        assertFalse(documents.get(3).has("status"));
    }

    private static ResultSet rowOf(String sql) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        if (sql.contains("FROM submission")) {
            when(rs.getLong("id")).thenReturn(2L);
            when(rs.getString("file_name")).thenReturn("report.pdf");
            when(rs.getString("parse_status")).thenReturn("SUCCESS");
        } else if (sql.contains("FROM evaluation_result")) {
            when(rs.getLong("id")).thenReturn(3L);
            when(rs.getString("content")).thenReturn("评语");
            when(rs.getString("task_title")).thenReturn("任务A");
            when(rs.getString("student_name")).thenReturn("张三");
        } else if (sql.contains("FROM sys_user")) {
            when(rs.getLong("id")).thenReturn(4L);
            when(rs.getString("username")).thenReturn("stu1");
            when(rs.getString("real_name")).thenReturn("学生一");
        } else {
            when(rs.getLong("id")).thenReturn(1L);
            when(rs.getString("title")).thenReturn("任务1");
            when(rs.getString("content")).thenReturn("描述");
            when(rs.getString("status")).thenReturn("PUBLISHED");
        }
        return rs;
    }

    private static Instant watermarkOf(SearchIndexSyncService service) {
        return (Instant) getField(service, "watermark");
    }

    @SuppressWarnings("unchecked")
    private static Set<String> knownIdsOf(SearchIndexSyncService service) {
        return (Set<String>) getField(service, "knownIds");
    }

    private static Object getField(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
