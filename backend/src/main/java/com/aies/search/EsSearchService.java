package com.aies.search;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.aies.common.RoleCodes;
import com.aies.security.LoginPrincipal;
import com.aies.security.PrincipalUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Elasticsearch 全文检索实现（唯一实现）。
 *
 * <p>查询走 {@code multi_match}（title^3, content），默认 BM25 排序；分页使用
 * {@code search_after} + {@code track_total_hits}，游标是 Base64(JSON sort 数组)。
 * 可见性以过滤条件注入：教师按 ownerId（任务归属教师）收敛，学生按
 * status/classId（本班已发布任务）与 studentId（本人提交/评价）收敛；
 * user 类型仅 ADMIN 可见。ES 不可用时返回空结果，不抛 500。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EsSearchService implements SearchService {

    private static final String TYPE_ALL = "all";
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 50;

    private final EsSearchGateway gateway;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;

    @Override
    public SearchPage search(String q, String type, int size, String cursor) {
        long start = System.nanoTime();
        String keyword = q == null ? "" : q.trim();
        if (keyword.isEmpty()) {
            return emptyPage(start);
        }
        int limit = clampSize(size);
        try {
            Query query = buildQuery(keyword, type);
            // 多取 1 条判断是否还有下一页，避免游标指向空尾页
            SearchResponse<SearchDocument> response =
                    gateway.search(query, limit + 1, decodeCursor(cursor));
            return toPage(response, keyword, limit, start);
        } catch (Exception ex) {
            log.warn("ES 全文检索失败，降级返回空结果: {}", ex.getMessage(), ex);
            return emptyPage(start);
        }
    }

    // ------------------------------------------------------------------ 查询构造

    private Query buildQuery(String keyword, String type) {
        BoolQuery.Builder bool = new BoolQuery.Builder();
        bool.must(m -> m.multiMatch(mm -> mm.query(keyword).fields("title^3", "content")));
        String normalizedType = normalizeType(type);
        if (!TYPE_ALL.equals(normalizedType)) {
            bool.filter(f -> f.term(t -> t.field("entityType").value(normalizedType)));
        }
        addVisibilityFilter(bool);
        return bool.build()._toQuery();
    }

    /** 可见性过滤。user 类型仅 ADMIN 可见：教师/学生都不返回 user 文档。 */
    private void addVisibilityFilter(BoolQuery.Builder bool) {
        LoginPrincipal principal = PrincipalUtils.current();
        String role = principal.role();
        if (RoleCodes.ADMIN.equals(role)) {
            return;
        }
        bool.mustNot(mn -> mn.term(t -> t.field("entityType").value("user")));
        if (RoleCodes.TEACHER.equals(role)) {
            bool.filter(f -> f.term(t -> t.field("ownerId").value(principal.userId())));
            return;
        }
        Long classId = studentClassId(principal.userId());
        bool.filter(f -> f.bool(fb -> fb
                .minimumShouldMatch("1")
                .should(s -> s.bool(sb -> sb
                        .must(m -> m.term(t -> t.field("entityType").value("task")))
                        .must(m -> m.term(t -> t.field("status").value("PUBLISHED")))
                        .must(m -> m.term(t -> t.field("classId")
                                .value(classId == null ? -1L : classId)))))
                .should(s -> s.bool(sb -> sb
                        .must(m -> m.term(t -> t.field("studentId").value(principal.userId())))
                        .must(m -> m.terms(tt -> tt.field("entityType").terms(tv -> tv.value(List.of(
                                FieldValue.of("submission"), FieldValue.of("evaluation"))))))))));
    }

    private Long studentClassId(long userId) {
        try {
            Number value = jdbc.queryForObject("SELECT class_id FROM sys_user WHERE id = ?",
                    Number.class, userId);
            return value == null ? null : value.longValue();
        } catch (DataAccessException ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 响应映射

    private SearchPage toPage(SearchResponse<SearchDocument> response, String keyword, int limit,
            long start) {
        List<Hit<SearchDocument>> hits = response.hits().hits();
        long total = response.hits().total() == null ? 0L : response.hits().total().value();
        List<SearchHit> records = new ArrayList<>();
        String nextCursor = null;
        int take = Math.min(hits.size(), limit);
        for (int i = 0; i < take; i += 1) {
            records.add(fromHit(hits.get(i), keyword));
        }
        if (hits.size() > limit && take > 0) {
            List<FieldValue> sortValues = hits.get(take - 1).sort();
            if (sortValues != null && !sortValues.isEmpty()) {
                nextCursor = encodeCursor(sortValues);
            }
        }
        return SearchPage.builder()
                .records(records)
                .total(total)
                .nextCursor(nextCursor)
                .tookMs(elapsedMs(start))
                .build();
    }

    private SearchHit fromHit(Hit<SearchDocument> hit, String keyword) {
        SearchDocument source = hit.source();
        return SearchHit.builder()
                .id(source.getEntityType() + ":" + source.getEntityId())
                .type(source.getEntityType())
                .title(source.getTitle())
                .snippet(SearchSnippets.build(source.getContent(), keyword))
                .url(source.getUrl())
                .score(hit.score() == null ? 0.0 : hit.score())
                .build();
    }

    private static String normalizeType(String type) {
        if (type == null) {
            return TYPE_ALL;
        }
        String value = type.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "task", "submission", "evaluation", "user" -> value;
            default -> TYPE_ALL;
        };
    }

    private static int clampSize(int size) {
        if (size <= 0) {
            return DEFAULT_SIZE;
        }
        return Math.min(size, MAX_SIZE);
    }

    private String encodeCursor(List<FieldValue> sortValues) {
        ArrayNode array = objectMapper.createArrayNode();
        for (FieldValue value : sortValues) {
            if (value.isString()) {
                array.add(value.stringValue());
            } else if (value.isLong()) {
                array.add(value.longValue());
            } else if (value.isDouble()) {
                array.add(value.doubleValue());
            } else if (value.isBoolean()) {
                array.add(value.booleanValue());
            }
        }
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(objectMapper.writeValueAsBytes(array));
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private List<FieldValue> decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return List.of();
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(cursor.getBytes(StandardCharsets.UTF_8));
            JsonNode node = objectMapper.readTree(decoded);
            if (!node.isArray()) {
                return List.of();
            }
            List<FieldValue> values = new ArrayList<>();
            for (JsonNode item : node) {
                values.add(toFieldValue(item));
            }
            return values;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static FieldValue toFieldValue(JsonNode item) {
        if (item.isNumber()) {
            return FieldValue.of(item.asDouble());
        }
        if (item.isBoolean()) {
            return FieldValue.of(item.asBoolean());
        }
        return FieldValue.of(item.asText());
    }

    private SearchPage emptyPage(long start) {
        return SearchPage.builder()
                .records(List.of())
                .total(0)
                .nextCursor(null)
                .tookMs(elapsedMs(start))
                .build();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
