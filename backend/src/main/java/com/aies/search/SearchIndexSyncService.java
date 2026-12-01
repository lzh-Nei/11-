package com.aies.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索索引同步（ES 写侧）。
 *
 * <p>提供单文档 upsert/delete 与全量 reindexAll；ES 关闭时全部方法为空操作。
 * reindexAll 在 search.es.enabled=true 时由 ApplicationRunner 异步触发一次，
 * 失败只告警，不影响应用启动。Canal 增量同步与全量重建共用同一套文档装配逻辑。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchIndexSyncService implements ApplicationRunner {

    private static final int BULK_BATCH = 200;

    private static final String TASK_SQL = """
            SELECT t.id, t.title, COALESCE(t.description, '') AS content, t.teacher_id, t.class_id,
                   t.status, t.create_time, c.class_name
            FROM task t LEFT JOIN `class` c ON c.id = t.class_id
            """;

    private static final String SUBMISSION_SQL = """
            SELECT s.id, s.file_name, s.student_id, s.parse_status, s.create_time,
                   t.title AS task_title, t.teacher_id, t.class_id, c.class_name,
                   u.real_name AS student_name
            FROM submission s
            JOIN task t ON t.id = s.task_id
            LEFT JOIN `class` c ON c.id = t.class_id
            LEFT JOIN sys_user u ON u.id = s.student_id
            """;

    private static final String EVALUATION_SQL = """
            SELECT er.id, COALESCE(er.ai_comment, '') AS content, er.status, er.total_score,
                   er.update_time, s.student_id, t.title AS task_title, t.teacher_id, t.class_id,
                   c.class_name, u.real_name AS student_name
            FROM evaluation_result er
            JOIN submission s ON s.id = er.submission_id
            JOIN task t ON t.id = s.task_id
            LEFT JOIN `class` c ON c.id = t.class_id
            LEFT JOIN sys_user u ON u.id = s.student_id
            """;

    private static final String USER_SQL = """
            SELECT u.id, u.username, u.real_name, u.class_id, u.status, u.update_time,
                   c.class_name, c.teacher_id
            FROM sys_user u LEFT JOIN `class` c ON c.id = u.class_id
            """;

    private final SearchProperties properties;
    private final EsSearchGateway gateway;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public void upsert(SearchHit hit) {
        if (!properties.getEs().isEnabled() || hit == null || hit.getId() == null) {
            return;
        }
        try {
            gateway.index(hit.getId(), toDocument(hit));
        } catch (Exception ex) {
            log.warn("ES 索引写入失败 uid={}: {}", hit.getId(), ex.getMessage());
        }
    }

    public void delete(String uid) {
        if (!properties.getEs().isEnabled() || uid == null) {
            return;
        }
        try {
            gateway.delete(uid);
        } catch (Exception ex) {
            log.warn("ES 索引删除失败 uid={}: {}", uid, ex.getMessage());
        }
    }

    /** Canal 增量的统一入口：按主键回查 DB 组装文档，行已删除则移除索引 */
    public void upsertById(String type, long id) {
        if (!properties.getEs().isEnabled()) {
            return;
        }
        SearchHit hit = loadHit(type, id);
        if (hit == null) {
            delete(type + ":" + id);
        } else {
            upsert(hit);
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.getEs().isEnabled()) {
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                reindexAll();
            } catch (Exception ex) {
                log.warn("ES 全量重建索引失败: {}", ex.getMessage(), ex);
            }
        }, "search-reindex");
        thread.setDaemon(true);
        thread.start();
    }

    public void reindexAll() {
        if (!properties.getEs().isEnabled()) {
            return;
        }
        long start = System.nanoTime();
        try {
            List<JsonNode> documents = new ArrayList<>();
            for (SearchHit hit : loadAllHits()) {
                documents.add(toDocument(hit));
            }
            gateway.deleteAll();
            for (int i = 0; i < documents.size(); i += BULK_BATCH) {
                gateway.bulk(documents.subList(i, Math.min(i + BULK_BATCH, documents.size())));
            }
            log.info("ES 全量重建索引完成 docs={} tookMs={}", documents.size(),
                    (System.nanoTime() - start) / 1_000_000);
        } catch (Exception ex) {
            log.warn("ES 全量重建索引失败: {}", ex.getMessage(), ex);
        }
    }

    // ------------------------------------------------------------------ 文档装配

    private JsonNode toDocument(SearchHit hit) {
        ObjectNode document = objectMapper.createObjectNode();
        document.put("uid", hit.getId());
        document.put("entityType", hit.getType());
        document.put("entityId", hit.getId().substring(hit.getId().indexOf(':') + 1));
        document.put("title", nvl(hit.getTitle()));
        document.put("content", nvl(hit.getContent()));
        document.put("url", nvl(hit.getUrl()));
        if (hit.getOwnerId() != null) {
            document.put("ownerId", hit.getOwnerId());
        }
        if (hit.getClassId() != null) {
            document.put("classId", hit.getClassId());
        }
        if (hit.getStudentId() != null) {
            document.put("studentId", hit.getStudentId());
        }
        if (hit.getStatus() != null) {
            document.put("status", hit.getStatus());
        }
        if (hit.getUpdatedAt() != null) {
            document.put("updatedAt", hit.getUpdatedAt());
        }
        document.set("meta", objectMapper.valueToTree(hit.getMeta()));
        return document;
    }

    private List<SearchHit> loadAllHits() {
        List<SearchHit> hits = new ArrayList<>();
        hits.addAll(jdbc.query(TASK_SQL, (rs, rowNum) -> mapTask(rs)));
        hits.addAll(jdbc.query(SUBMISSION_SQL, (rs, rowNum) -> mapSubmission(rs)));
        hits.addAll(jdbc.query(EVALUATION_SQL, (rs, rowNum) -> mapEvaluation(rs)));
        hits.addAll(jdbc.query(USER_SQL, (rs, rowNum) -> mapUser(rs)));
        return hits;
    }

    private SearchHit loadHit(String type, long id) {
        List<SearchHit> hits = switch (type) {
            case "task" -> jdbc.query(TASK_SQL + " WHERE t.id = ?", (rs, rowNum) -> mapTask(rs), id);
            case "submission" -> jdbc.query(SUBMISSION_SQL + " WHERE s.id = ?",
                    (rs, rowNum) -> mapSubmission(rs), id);
            case "evaluation" -> jdbc.query(EVALUATION_SQL + " WHERE er.id = ?",
                    (rs, rowNum) -> mapEvaluation(rs), id);
            case "user" -> jdbc.query(USER_SQL + " WHERE u.id = ?", (rs, rowNum) -> mapUser(rs), id);
            default -> List.of();
        };
        return hits.isEmpty() ? null : hits.get(0);
    }

    private SearchHit mapTask(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String status = rs.getString("status");
        Map<String, Object> meta = new LinkedHashMap<>();
        putIfPresent(meta, "className", rs.getString("class_name"));
        putIfPresent(meta, "status", status);
        return SearchHit.builder()
                .id("task:" + id)
                .type("task")
                .title(nvl(rs.getString("title")))
                .content(nvl(rs.getString("content")))
                .url("/tasks?focus=" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .classId(nullableLong(rs, "class_id"))
                .status(status)
                .updatedAt(toIso(rs.getTimestamp("create_time")))
                .meta(meta)
                .build();
    }

    private SearchHit mapSubmission(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String fileName = nvl(rs.getString("file_name"));
        String status = rs.getString("parse_status");
        Map<String, Object> meta = new LinkedHashMap<>();
        putIfPresent(meta, "className", rs.getString("class_name"));
        putIfPresent(meta, "taskTitle", rs.getString("task_title"));
        putIfPresent(meta, "studentName", rs.getString("student_name"));
        putIfPresent(meta, "status", status);
        return SearchHit.builder()
                .id("submission:" + id)
                .type("submission")
                .title(fileName)
                .content(fileName)
                .url("/submissions?focus=" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .classId(nullableLong(rs, "class_id"))
                .studentId(nullableLong(rs, "student_id"))
                .status(status)
                .updatedAt(toIso(rs.getTimestamp("create_time")))
                .meta(meta)
                .build();
    }

    private SearchHit mapEvaluation(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String taskTitle = nvl(rs.getString("task_title"));
        String studentName = nvl(rs.getString("student_name"));
        String status = rs.getString("status");
        Map<String, Object> meta = new LinkedHashMap<>();
        putIfPresent(meta, "className", rs.getString("class_name"));
        putIfPresent(meta, "taskTitle", taskTitle);
        putIfPresent(meta, "studentName", studentName);
        putIfPresent(meta, "status", status);
        Object totalScore = rs.getObject("total_score");
        if (totalScore != null) {
            meta.put("totalScore", totalScore);
        }
        String title = studentName.isEmpty() ? taskTitle : taskTitle + " - " + studentName;
        return SearchHit.builder()
                .id("evaluation:" + id)
                .type("evaluation")
                .title(title)
                .content(nvl(rs.getString("content")))
                .url("/evaluations/" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .classId(nullableLong(rs, "class_id"))
                .studentId(nullableLong(rs, "student_id"))
                .status(status)
                .updatedAt(toIso(rs.getTimestamp("update_time")))
                .meta(meta)
                .build();
    }

    private SearchHit mapUser(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String username = nvl(rs.getString("username"));
        String realName = nvl(rs.getString("real_name"));
        String status = String.valueOf(rs.getInt("status"));
        Map<String, Object> meta = new LinkedHashMap<>();
        putIfPresent(meta, "className", rs.getString("class_name"));
        putIfPresent(meta, "status", status);
        return SearchHit.builder()
                .id("user:" + id)
                .type("user")
                .title(realName)
                .content(username + " " + realName)
                .url("/modules?group=admin&child=users&focus=" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .classId(nullableLong(rs, "class_id"))
                .status(status)
                .updatedAt(toIso(rs.getTimestamp("update_time")))
                .meta(meta)
                .build();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static String toIso(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime().toString();
    }

    private static void putIfPresent(Map<String, Object> meta, String key, Object value) {
        if (value != null && !(value instanceof String text && text.isBlank())) {
            meta.put(key, value);
        }
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}
