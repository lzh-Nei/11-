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
            SearchPage page = toPage(response, keyword, limit, start);
            if (page.getNextCursor() == null && response.pitId() != null) {
                gateway.close(response.pitId());
            }
            return page;
        } catch (Exception ex) {
            log.warn("ES 全文检索失败，降级返回空结果: {}", ex.getMessage(), ex);
            return emptyPage(start);
        }
    }

    // ------------------------------------------------------------------ 查询构造

    private Query buildQuery(String keyword, String type) {
        BoolQuery.Builder bool = new BoolQuery.Builder();
        // must：关键词打分，命中结果按相关性排序（title 权重 3 倍）
        bool.must(m -> m.bool(b -> b.minimumShouldMatch("1")
                .should(s -> s.multiMatch(mm -> mm.query(keyword).fields("title^3", "content")
                        .operator(co.elastic.clients.elasticsearch._types.query_dsl.Operator.And)))
                .should(s -> s.multiMatch(mm -> mm.query(keyword).fields("title.partial^2", "content.partial")
                        .minimumShouldMatch("80%").boost(0.45f)))
                .should(s -> s.matchPhrase(p -> p.field("title").query(keyword).boost(5f)))
                .should(s -> s.term(t -> t.field("title.exact").value(keyword).boost(10f)))));
        String normalizedType = normalizeType(type);
        if (!TYPE_ALL.equals(normalizedType)) {
            // filter：类型硬过滤，只做"是/否"判断，不参与打分
            bool.filter(f -> f.term(t -> t.field("entityType").value(normalizedType)));
        }
        // 最后把权限条件也挂进查询（见 addVisibilityFilter）
        addVisibilityFilter(bool);
        return bool.build()._toQuery();
    }

    /**
     * 可见性过滤：把「谁能看什么」翻译成查询条件，下沉到 ES 里过滤，
     * 而不是查出全部再在内存里挑（那样会分页错乱、还可能越权）。
     */
    private void addVisibilityFilter(BoolQuery.Builder bool) {
        // ① 从登录态拿当前用户 + 角色
        LoginPrincipal principal = PrincipalUtils.current();
        String role = principal.role();
        // ② 管理员：不加任何限制，全量可见
        if (RoleCodes.ADMIN.equals(role)) {
            return;
        }
        // ③ 非管理员都看不到"用户"这类文档
        bool.mustNot(mn -> mn.term(t -> t.field("entityType").value("user")));
        // ④ 教师：只看自己创建的（ownerId = 自己）
        if (RoleCodes.TEACHER.equals(role)) {
            bool.filter(f -> f.term(t -> t.field("ownerId").value(principal.userId())));
            return;
        }
        // ⑤ 学生：先查自己属于哪个班
        Long classId = studentClassId(principal.userId());
        // 下面两个 should 满足任意一个即可（minimumShouldMatch=1，即"并集"）
        bool.filter(f -> f.bool(fb -> fb
                .minimumShouldMatch("1")
                // 分支A：本班已发布的任务（task + PUBLISHED + 本班 classId）
                .should(s -> s.bool(sb -> sb
                        .must(m -> m.term(t -> t.field("entityType").value("task")))
                        .must(m -> m.term(t -> t.field("status").value("PUBLISHED")))
                        .must(m -> m.term(t -> t.field("classId")
                                .value(classId == null ? -1L : classId)))))
                // 分支B：本人提交 / 本人评价（studentId = 自己）
                .should(s -> s.bool(sb -> sb
                        .must(m -> m.term(t -> t.field("studentId").value(principal.userId())))
                        .must(m -> m.terms(tt -> tt.field("entityType").terms(tv -> tv.value(List.of(
                                FieldValue.of("submission"), FieldValue.of("evaluation"))))))))));
    }

    /** 查学生所属班级；查不到（如未分班）返回 null，由调用方用 -1 兜底，避免影响搜索 */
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
        // 只取前 limit 条作为本页结果（多取的那 1 条只用来判断下一页）
        int take = Math.min(hits.size(), limit);
        for (int i = 0; i < take; i += 1) {
            records.add(fromHit(hits.get(i), keyword));
        }
        // 返回数量 > limit，说明还有下一页，用最后一页的排序值生成游标
        if (hits.size() > limit && take > 0) {
            List<FieldValue> sortValues = hits.get(take - 1).sort();
            if (sortValues != null && !sortValues.isEmpty()) {
                List<FieldValue> values = new ArrayList<>(sortValues);
                if (response.pitId() != null) {
                    values.add(FieldValue.of(gateway.remember(response.pitId())));
                }
                nextCursor = encodeCursor(values);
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
        if (item.isIntegralNumber()) {
            return FieldValue.of(item.longValue());
        }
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
