package com.aies.search;

import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 全文检索查询装配单测：可见性过滤、类型过滤、游标分页与降级口径。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EsSearchServiceTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Mock
    private EsSearchGateway gateway;
    @Mock
    private JdbcTemplate jdbc;

    private EsSearchService service() {
        return new EsSearchService(gateway, OBJECT_MAPPER, jdbc);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("空关键词直接返回空页，不访问 ES")
    void blankKeywordSkipsEs() throws Exception {
        SearchPage page = service().search("   ", "all", 20, null);

        assertEquals(0, page.getTotal());
        assertTrue(page.getRecords().isEmpty());
        verify(gateway, never()).search(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("管理员查询不注入可见性过滤，类型过滤生效")
    void adminQueryHasNoVisibilityFilter() throws Exception {
        login(1L, "ADMIN");
        when(gateway.search(org.mockito.ArgumentMatchers.any())).thenReturn(emptyHits());

        ArgumentCaptor<JsonNode> captor = ArgumentCaptor.forClass(JsonNode.class);
        service().search("任务", "task", 20, null);
        verify(gateway).search(captor.capture());

        JsonNode bool = captor.getValue().path("query").path("bool");
        assertFalse(bool.has("must_not"));
        JsonNode filter = bool.path("filter");
        assertEquals(1, filter.size());
        assertEquals("task", filter.get(0).path("term").path("entityType").asText());
    }

    @Test
    @DisplayName("教师按 ownerId 收敛且看不到用户文档")
    void teacherQueryFiltersByOwner() throws Exception {
        login(7L, "TEACHER");
        when(gateway.search(org.mockito.ArgumentMatchers.any())).thenReturn(emptyHits());

        ArgumentCaptor<JsonNode> captor = ArgumentCaptor.forClass(JsonNode.class);
        service().search("任务", "all", 20, null);
        verify(gateway).search(captor.capture());

        JsonNode bool = captor.getValue().path("query").path("bool");
        assertEquals(7L, bool.path("filter").get(0).path("term").path("ownerId").asLong());
        assertEquals("user", bool.path("must_not").get(0).path("term").path("entityType").asText());
    }

    @Test
    @DisplayName("学生可见性=本班已发布任务 或 本人提交/评价")
    void studentQueryUsesPublishedTaskAndOwnDocuments() throws Exception {
        login(9L, "STUDENT");
        when(jdbc.queryForObject(anyString(), eq(Number.class), org.mockito.ArgumentMatchers.any()))
                .thenReturn(3L);
        when(gateway.search(org.mockito.ArgumentMatchers.any())).thenReturn(emptyHits());

        ArgumentCaptor<JsonNode> captor = ArgumentCaptor.forClass(JsonNode.class);
        service().search("任务", "all", 20, null);
        verify(gateway).search(captor.capture());

        JsonNode should = captor.getValue().path("query").path("bool")
                .path("filter").get(0).path("bool").path("should");
        assertEquals(2, should.size());
        JsonNode taskMust = should.get(0).path("bool").path("must");
        assertEquals("PUBLISHED", taskMust.get(1).path("term").path("status").asText());
        assertEquals(3L, taskMust.get(2).path("term").path("classId").asLong());
        assertEquals(9L, should.get(1).path("bool").path("must").get(0)
                .path("term").path("studentId").asLong());
    }

    @Test
    @DisplayName("命中映射为对外契约字段并生成下一页游标")
    void hitsAreMappedWithSnippetAndCursor() throws Exception {
        login(1L, "ADMIN");
        String payload = """
                {"hits":{"total":{"value":2},"hits":[
                  {"_score":3.5,"_source":{"entityType":"task","entityId":"9","title":"任务9",
                   "content":"任务9 的正文内容","url":"/tasks?focus=9"},"sort":[3.5,"9"]},
                  {"_score":1.0,"_source":{"entityType":"task","entityId":"8","title":"任务8",
                   "content":"其他","url":"/tasks?focus=8"},"sort":[1.0,"8"]}
                ]}}
                """;
        when(gateway.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(OBJECT_MAPPER.readTree(payload));

        SearchPage page = service().search("任务", "all", 1, null);

        assertEquals(2, page.getTotal());
        assertEquals(1, page.getRecords().size());
        SearchHit hit = page.getRecords().get(0);
        assertEquals("task:9", hit.getId());
        assertEquals("task", hit.getType());
        assertEquals("任务9", hit.getTitle());
        assertEquals(3.5, hit.getScore());
        assertTrue(hit.getSnippet().contains("任务9"));
        assertNotNull(page.getNextCursor());
        JsonNode decoded = OBJECT_MAPPER.readTree(
                Base64.getUrlDecoder().decode(page.getNextCursor()));
        assertEquals("[3.5,\"9\"]", decoded.toString());
    }

    @Test
    @DisplayName("游标回放为 search_after，非法游标忽略")
    void cursorIsReplayedAsSearchAfter() throws Exception {
        login(1L, "ADMIN");
        when(gateway.search(org.mockito.ArgumentMatchers.any())).thenReturn(emptyHits());
        String cursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("[3.5,\"9\"]".getBytes(StandardCharsets.UTF_8));

        ArgumentCaptor<JsonNode> captor = ArgumentCaptor.forClass(JsonNode.class);
        service().search("任务", "all", 20, cursor);
        verify(gateway).search(captor.capture());
        assertEquals(2, captor.getValue().path("search_after").size());

        service().search("任务", "all", 20, "not-base64!!");
        verify(gateway, org.mockito.Mockito.times(2))
                .search(captor.capture());
        assertFalse(captor.getValue().has("search_after"));
    }

    @Test
    @DisplayName("ES 不可用时降级为空结果页")
    void esFailureDegradesToEmptyPage() throws Exception {
        login(1L, "ADMIN");
        when(gateway.search(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new IOException("es down"));

        SearchPage page = service().search("任务", "all", 20, null);

        assertEquals(0, page.getTotal());
        assertTrue(page.getRecords().isEmpty());
        assertNull(page.getNextCursor());
    }

    private JsonNode emptyHits() throws IOException {
        return OBJECT_MAPPER.readTree("""
                {"hits":{"total":{"value":0},"hits":[]}}
                """);
    }

    private static void login(long userId, String role) {
        LoginPrincipal principal = new LoginPrincipal(userId, "jti", "token", role,
                System.currentTimeMillis() + 60_000);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}
