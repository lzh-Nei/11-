package com.aies.search;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.TotalHitsRelation;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
        verify(gateway, never()).search(any(), anyInt(), any());
    }

    @Test
    @DisplayName("管理员查询不注入可见性过滤，类型过滤生效")
    void adminQueryHasNoVisibilityFilter() throws Exception {
        login(1L, "ADMIN");
        when(gateway.search(any(Query.class), anyInt(), any())).thenReturn(emptyResponse());

        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        service().search("任务", "task", 20, null);
        verify(gateway).search(captor.capture(), anyInt(), any());

        BoolQuery bool = captor.getValue().bool();
        assertTrue(bool.mustNot() == null || bool.mustNot().isEmpty());
        assertEquals(1, bool.filter().size());
        assertEquals("entityType", bool.filter().get(0).term().field());
        assertEquals("task", bool.filter().get(0).term().value().stringValue());
    }

    @Test
    @DisplayName("教师按 ownerId 收敛且看不到用户文档")
    void teacherQueryFiltersByOwner() throws Exception {
        login(7L, "TEACHER");
        when(gateway.search(any(Query.class), anyInt(), any())).thenReturn(emptyResponse());

        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        service().search("任务", "all", 20, null);
        verify(gateway).search(captor.capture(), anyInt(), any());

        BoolQuery bool = captor.getValue().bool();
        assertEquals(7L, bool.filter().get(0).term().value().longValue());
        assertEquals("entityType", bool.mustNot().get(0).term().field());
        assertEquals("user", bool.mustNot().get(0).term().value().stringValue());
    }

    @Test
    @DisplayName("学生可见性=本班已发布任务 或 本人提交/评价")
    void studentQueryUsesPublishedTaskAndOwnDocuments() throws Exception {
        login(9L, "STUDENT");
        when(jdbc.queryForObject(anyString(), eq(Number.class), any()))
                .thenReturn(3L);
        when(gateway.search(any(Query.class), anyInt(), any())).thenReturn(emptyResponse());

        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        service().search("任务", "all", 20, null);
        verify(gateway).search(captor.capture(), anyInt(), any());

        BoolQuery outer = captor.getValue().bool().filter().get(0).bool();
        assertEquals(2, outer.should().size());
        List<Query> taskMust = outer.should().get(0).bool().must();
        assertEquals("entityType", taskMust.get(0).term().field());
        assertEquals("task", taskMust.get(0).term().value().stringValue());
        assertEquals("PUBLISHED", taskMust.get(1).term().value().stringValue());
        assertEquals(3L, taskMust.get(2).term().value().longValue());
        List<Query> ownMust = outer.should().get(1).bool().must();
        assertEquals(9L, ownMust.get(0).term().value().longValue());
        List<FieldValue> ownTypes = ownMust.get(1).terms().terms().value();
        assertEquals("submission", ownTypes.get(0).stringValue());
        assertEquals("evaluation", ownTypes.get(1).stringValue());
    }

    @Test
    @DisplayName("命中映射为对外契约字段并生成下一页游标")
    void hitsAreMappedWithSnippetAndCursor() throws Exception {
        login(1L, "ADMIN");
        when(gateway.search(any(Query.class), anyInt(), any())).thenReturn(twoHitResponse());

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
        when(gateway.search(any(Query.class), anyInt(), any())).thenReturn(emptyResponse());
        String cursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("[3.5,\"9\"]".getBytes(StandardCharsets.UTF_8));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<FieldValue>> captor = ArgumentCaptor.forClass(List.class);
        service().search("任务", "all", 20, cursor);
        service().search("任务", "all", 20, "not-base64!!");
        verify(gateway, times(2)).search(any(Query.class), anyInt(), captor.capture());

        assertEquals(2, captor.getAllValues().get(0).size());
        assertTrue(captor.getAllValues().get(1).isEmpty());
    }

    @Test
    @DisplayName("ES 不可用时降级为空结果页")
    void esFailureDegradesToEmptyPage() throws Exception {
        login(1L, "ADMIN");
        when(gateway.search(any(Query.class), anyInt(), any()))
                .thenThrow(new IOException("es down"));

        SearchPage page = service().search("任务", "all", 20, null);

        assertEquals(0, page.getTotal());
        assertTrue(page.getRecords().isEmpty());
        assertNull(page.getNextCursor());
    }

    private static SearchResponse<SearchDocument> emptyResponse() {
        return SearchResponse.of(r -> r
                .took(0)
                .timedOut(false)
                .shards(s -> s.total(0).successful(0).skipped(0).failed(0))
                .hits(h -> h
                        .total(t -> t.value(0).relation(TotalHitsRelation.Eq))
                        .hits(List.<Hit<SearchDocument>>of())));
    }

    private static SearchResponse<SearchDocument> twoHitResponse() {
        SearchDocument doc9 = SearchDocument.builder()
                .entityType("task").entityId("9").title("任务9")
                .content("任务9 的正文内容").url("/tasks?focus=9").build();
        SearchDocument doc8 = SearchDocument.builder()
                .entityType("task").entityId("8").title("任务8")
                .content("其他").url("/tasks?focus=8").build();
        return SearchResponse.of(r -> r
                .took(0)
                .timedOut(false)
                .shards(s -> s.total(0).successful(0).skipped(0).failed(0))
                .hits(h -> h
                        .total(t -> t.value(2).relation(TotalHitsRelation.Eq))
                        .hits(List.of(
                                hit(doc9, 3.5, FieldValue.of(3.5), FieldValue.of("9")),
                                hit(doc8, 1.0, FieldValue.of(1.0), FieldValue.of("8"))))));
    }

    private static Hit<SearchDocument> hit(SearchDocument source, double score, FieldValue... sort) {
        return Hit.of(h -> h.index("aies_search").id(source.getEntityId())
                .source(source).score(score).sort(List.of(sort)));
    }

    private static void login(long userId, String role) {
        LoginPrincipal principal = new LoginPrincipal(userId, "jti", "token", role,
                System.currentTimeMillis() + 60_000);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}
