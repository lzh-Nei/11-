package com.aies.search;

import com.aies.security.LoginPrincipal;
import com.aies.security.PrincipalUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Elasticsearch 全文检索实现（search.es.enabled=true 时装配）。
 *
 * <p>查询走 {@code multi_match}（title^3, content），默认 BM25 排序；分页使用
 * {@code search_after} + {@code track_total_hits}，游标是 Base64(JSON sort 数组)。
 * 可见性以过滤条件注入：教师按 ownerId（任务归属教师）收敛，学生按
 * status/classId（本班已发布任务）与 studentId（本人提交/评价）收敛；
 * user 类型仅 ADMIN 可见。ES 不可用时统一降级为空结果，不抛 500。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "search.es.enabled", havingValue = "true")
public class EsSearchService implements SearchService {

    private static final String ENGINE = "elasticsearch";
    private static final String TYPE_ALL = "all";
    private static final String ROLE_ADMIN = "ADMIN";
    private static final String ROLE_TEACHER = "TEACHER";
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 50;
    private static final int DEFAULT_SUGGEST_LIMIT = 8;
    private static final int MAX_SUGGEST_LIMIT = 20;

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
            ObjectNode body = objectMapper.createObjectNode();
            // 多取 1 条判断是否还有下一页，避免游标指向空尾页
            body.put("size", limit + 1);
            body.put("track_total_hits", true);
            body.set("query", buildQuery(keyword, type, false));
            ArrayNode sort = body.putArray("sort");
            sort.addObject().put("_score", "desc");
            sort.addObject().put("entityId", "desc");
            JsonNode searchAfter = decodeCursor(cursor);
            if (searchAfter != null) {
                body.set("search_after", searchAfter);
            }
            JsonNode response = gateway.search(body);
            return toPage(response, keyword, limit, start);
        } catch (Exception ex) {
            log.warn("ES 全文检索失败，降级返回空结果: {}", ex.getMessage(), ex);
            return emptyPage(start);
        }
    }

    @Override
    public SuggestPage suggest(String q, int limit) {
        long start = System.nanoTime();
        String keyword = q == null ? "" : q.trim();
        if (keyword.isEmpty()) {
            return emptySuggestPage(start);
        }
        int max = clampSuggestLimit(limit);
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("size", Math.max(max * 3, max));
            body.set("query", buildQuery(keyword, TYPE_ALL, true));
            ArrayNode sourceFields = body.putArray("_source");
            sourceFields.add("entityType");
            sourceFields.add("entityId");
            sourceFields.add("title");
            sourceFields.add("url");
            JsonNode response = gateway.search(body);
            List<Suggestion> records = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (JsonNode item : response.path("hits").path("hits")) {
                JsonNode source = item.path("_source");
                String text = source.path("title").asText("");
                String type = source.path("entityType").asText("");
                if (text.isBlank() || !seen.add(type + ":" + text)) {
                    continue;
                }
                records.add(Suggestion.builder()
                        .text(text)
                        .type(type)
                        .count(1)
                        .url(source.path("url").asText(""))
                        .build());
                if (records.size() >= max) {
                    break;
                }
            }
            return SuggestPage.builder()
                    .records(records)
                    .tookMs(elapsedMs(start))
                    .engine(ENGINE)
                    .build();
        } catch (Exception ex) {
            log.warn("ES 搜索建议失败，降级返回空结果: {}", ex.getMessage(), ex);
            return emptySuggestPage(start);
        }
    }

    // ------------------------------------------------------------------ 查询构造

    private ObjectNode buildQuery(String keyword, String type, boolean suggest) {
        ObjectNode bool = objectMapper.createObjectNode();
        ArrayNode must = bool.putArray("must");
        ObjectNode multiMatch = must.addObject().putObject("multi_match");
        multiMatch.put("query", keyword);
        ArrayNode fields = multiMatch.putArray("fields");
        fields.add("title^3");
        fields.add("content");
        if (suggest) {
            multiMatch.put("type", "phrase_prefix");
        }
        ArrayNode filter = bool.putArray("filter");
        String normalizedType = normalizeType(type);
        if (!TYPE_ALL.equals(normalizedType)) {
            filter.addObject().putObject("term").put("entityType", normalizedType);
        }
        addVisibilityFilter(bool, filter);
        ObjectNode query = objectMapper.createObjectNode();
        query.set("bool", bool);
        return query;
    }

    /**
     * 可见性过滤。user 类型仅 ADMIN 可见：教师/学生都不返回 user 文档。
     */
    private void addVisibilityFilter(ObjectNode boolNode, ArrayNode filter) {
        LoginPrincipal principal = PrincipalUtils.current();
        String role = principal.role();
        if (ROLE_ADMIN.equals(role)) {
            return;
        }
        ArrayNode mustNot = boolNode.putArray("must_not");
        mustNot.addObject().putObject("term").put("entityType", "user");
        if (ROLE_TEACHER.equals(role)) {
            filter.addObject().putObject("term").put("ownerId", principal.userId());
            return;
        }
        Long classId = studentClassId(principal.userId());
        ObjectNode wrapper = filter.addObject();
        ObjectNode shouldBool = wrapper.putObject("bool");
        shouldBool.put("minimum_should_match", 1);
        ArrayNode should = shouldBool.putArray("should");

        ObjectNode taskClause = should.addObject().putObject("bool");
        ArrayNode taskMust = taskClause.putArray("must");
        taskMust.addObject().putObject("term").put("entityType", "task");
        taskMust.addObject().putObject("term").put("status", "PUBLISHED");
        taskMust.addObject().putObject("term").put("classId", classId == null ? -1L : classId);

        ObjectNode ownClause = should.addObject().putObject("bool");
        ArrayNode ownMust = ownClause.putArray("must");
        ownMust.addObject().putObject("term").put("studentId", principal.userId());
        ObjectNode typeTerms = ownMust.addObject().putObject("terms");
        ArrayNode typeValues = typeTerms.putArray("entityType");
        typeValues.add("submission");
        typeValues.add("evaluation");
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

    private SearchPage toPage(JsonNode response, String keyword, int limit, long start) {
        JsonNode hitsNode = response.path("hits");
        long total = hitsNode.path("total").path("value").asLong(0);
        JsonNode items = hitsNode.path("hits");
        List<SearchHit> records = new ArrayList<>();
        String nextCursor = null;
        if (items.isArray()) {
            int take = Math.min(items.size(), limit);
            for (int i = 0; i < take; i += 1) {
                records.add(fromHit(items.get(i), keyword));
            }
            if (items.size() > limit && take > 0) {
                JsonNode sortValues = items.get(take - 1).path("sort");
                if (sortValues.isArray()) {
                    nextCursor = encodeCursor(sortValues);
                }
            }
        }
        return SearchPage.builder()
                .records(records)
                .total(total)
                .nextCursor(nextCursor)
                .tookMs(elapsedMs(start))
                .engine(ENGINE)
                .build();
    }

    private SearchHit fromHit(JsonNode item, String keyword) {
        JsonNode source = item.path("_source");
        String type = source.path("entityType").asText("");
        String entityId = source.path("entityId").asText("");
        String content = source.path("content").asText("");
        Map<String, Object> meta = new LinkedHashMap<>();
        JsonNode metaNode = source.path("meta");
        if (metaNode.isObject()) {
            meta = objectMapper.convertValue(metaNode, new TypeReference<Map<String, Object>>() {
            });
        }
        return SearchHit.builder()
                .id(type + ":" + entityId)
                .type(type)
                .title(source.path("title").asText(""))
                .snippet(SearchSnippets.build(content, keyword))
                .url(source.path("url").asText(""))
                .score(item.path("_score").asDouble(0))
                .meta(meta)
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

    private static int clampSuggestLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_SUGGEST_LIMIT;
        }
        return Math.min(limit, MAX_SUGGEST_LIMIT);
    }

    private String encodeCursor(JsonNode sortValues) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(objectMapper.writeValueAsBytes(sortValues));
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private JsonNode decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(cursor.getBytes(StandardCharsets.UTF_8));
            JsonNode node = objectMapper.readTree(decoded);
            return node.isArray() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private SearchPage emptyPage(long start) {
        return SearchPage.builder()
                .records(List.of())
                .total(0)
                .nextCursor(null)
                .tookMs(elapsedMs(start))
                .engine(ENGINE)
                .build();
    }

    private SuggestPage emptySuggestPage(long start) {
        return SuggestPage.builder()
                .records(List.of())
                .tookMs(elapsedMs(start))
                .engine(ENGINE)
                .build();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
