package com.aies.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 检索索引同步（DB → ES 写侧）。
 *
 * <p>启动时异步全量重建索引；运行期按 {@code search.sync-ms} 定时增量轮询：
 * task/evaluation_result/sys_user 按 update_time、submission 按 create_time
 * 取回水位之后的变更行重新写索引（带 overlap 回看窗口），并用一次 UNION 查询
 * 取库内现存主键集合，移除已删除文档。全量重建失败时下一轮轮询自动重试，
 * ES 不可用不影响应用启动。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchIndexSyncService implements ApplicationRunner {

    private static final int BULK_BATCH = 200;

    private static final String TASK_SQL = """
            SELECT t.id, t.title, COALESCE(t.description, '') AS content,
                   t.teacher_id, t.class_id, t.status
            FROM task t
            """;

    private static final String SUBMISSION_SQL = """
            SELECT s.id, s.file_name, s.student_id, s.parse_status, t.teacher_id
            FROM submission s
            JOIN task t ON t.id = s.task_id
            """;

    private static final String EVALUATION_SQL = """
            SELECT er.id, COALESCE(er.ai_comment, '') AS content, er.status, s.student_id,
                   t.teacher_id, t.title AS task_title, u.real_name AS student_name
            FROM evaluation_result er
            JOIN submission s ON s.id = er.submission_id
            JOIN task t ON t.id = s.task_id
            LEFT JOIN sys_user u ON u.id = s.student_id
            """;

    private static final String USER_SQL = """
            SELECT u.id, u.username, u.real_name
            FROM sys_user u
            """;

    // 增量轮询：submission 无 update_time 列，按 create_time 取变更
    private static final String TASK_INC_SQL = TASK_SQL + " WHERE t.update_time > ?";
    private static final String SUBMISSION_INC_SQL = SUBMISSION_SQL + " WHERE s.create_time > ?";
    private static final String EVALUATION_INC_SQL = EVALUATION_SQL + " WHERE er.update_time > ?";
    private static final String USER_INC_SQL = USER_SQL + " WHERE u.update_time > ?";

    /** 库内现存主键（type:id）：一次 UNION 替代四张表四次全表查询 */
    private static final String ALL_IDS_SQL = """
            SELECT 'task' AS entity_type, id FROM task
            UNION ALL SELECT 'submission', id FROM submission
            UNION ALL SELECT 'evaluation', id FROM evaluation_result
            UNION ALL SELECT 'user', id FROM sys_user
            """;

    private final SearchProperties properties;
    private final EsSearchGateway gateway;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    /** 索引已知文档 uid（type:id），用于增量轮询时移除库内已删除的行 */
    private final Set<String> knownIds = ConcurrentHashMap.newKeySet();

    /** 增量水位：早于该时间写入库的行视为已同步；EPOCH 表示尚未完成全量重建 */
    private volatile Instant watermark = Instant.EPOCH;

    private final AtomicBoolean reindexing = new AtomicBoolean();

    @Override
    public void run(ApplicationArguments args) {
        Thread thread = new Thread(this::reindexAll, "search-reindex");
        thread.setDaemon(true);
        thread.start();
    }

    /** 定时增量同步；尚未全量重建成功时（ES 启动较慢）每个周期重试一次重建 */
    @Scheduled(fixedDelayString = "${search.sync-ms:30000}",
            initialDelayString = "${search.sync-ms:30000}")
    public void incrementalSync() {
        if (watermark.equals(Instant.EPOCH)) {
            reindexAll();
            return;
        }
        if (reindexing.get()) {
            return;
        }
        Instant cycleStart = Instant.now();
        Instant since = watermark.minusSeconds(Math.max(properties.getOverlapSeconds(), 0));
        try {
            syncChanged(TASK_INC_SQL, since, (rs, rowNum) -> mapTask(rs));
            syncChanged(SUBMISSION_INC_SQL, since, (rs, rowNum) -> mapSubmission(rs));
            syncChanged(EVALUATION_INC_SQL, since, (rs, rowNum) -> mapEvaluation(rs));
            syncChanged(USER_INC_SQL, since, (rs, rowNum) -> mapUser(rs));
            removeDeleted();
            watermark = cycleStart;
        } catch (Exception ex) {
            log.warn("ES 增量同步失败: {}", ex.getMessage());
        }
    }

    /** 全量重建索引并刷新增量水位与已知文档集合；失败留待下一轮轮询重试 */
    private void reindexAll() {
        if (!reindexing.compareAndSet(false, true)) {
            return;
        }
        long start = System.nanoTime();
        Instant startedAt = Instant.now();
        try {
            List<JsonNode> documents = loadAllDocuments();
            gateway.deleteAll();
            for (int i = 0; i < documents.size(); i += BULK_BATCH) {
                gateway.bulk(documents.subList(i, Math.min(i + BULK_BATCH, documents.size())));
            }
            knownIds.clear();
            for (JsonNode document : documents) {
                knownIds.add(document.path("uid").asText());
            }
            watermark = startedAt;
            log.info("ES 全量重建索引完成 docs={} tookMs={}", documents.size(),
                    (System.nanoTime() - start) / 1_000_000);
        } catch (Exception ex) {
            log.warn("ES 全量重建索引失败（下一轮轮询重试）: {}", ex.getMessage());
        } finally {
            reindexing.set(false);
        }
    }

    // ------------------------------------------------------------------ 增量同步

    private void syncChanged(String sql, Instant since, RowMapper<SearchHit> mapper)
            throws IOException {
        List<SearchHit> hits = jdbc.query(sql, mapper, Timestamp.from(since));
        if (hits.isEmpty()) {
            return;
        }
        List<JsonNode> documents = new ArrayList<>(hits.size());
        for (SearchHit hit : hits) {
            documents.add(toDocument(hit));
            knownIds.add(hit.getId());
        }
        for (int i = 0; i < documents.size(); i += BULK_BATCH) {
            gateway.bulk(documents.subList(i, Math.min(i + BULK_BATCH, documents.size())));
        }
        log.info("ES 增量同步 docs={}", documents.size());
    }

    /** 对比库内现存主键与索引已知集合，移除已删除行的文档 */
    private void removeDeleted() throws IOException {
        Set<String> current = new HashSet<>();
        jdbc.query(ALL_IDS_SQL, rs -> {
            current.add(rs.getString("entity_type") + ":" + rs.getLong("id"));
        });
        for (String uid : new ArrayList<>(knownIds)) {
            if (!current.contains(uid)) {
                gateway.delete(uid);
                knownIds.remove(uid);
                log.info("ES 移除已删除文档 uid={}", uid);
            }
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
        return document;
    }

    private List<JsonNode> loadAllDocuments() {
        List<SearchHit> hits = new ArrayList<>();
        hits.addAll(jdbc.query(TASK_SQL, (rs, rowNum) -> mapTask(rs)));
        hits.addAll(jdbc.query(SUBMISSION_SQL, (rs, rowNum) -> mapSubmission(rs)));
        hits.addAll(jdbc.query(EVALUATION_SQL, (rs, rowNum) -> mapEvaluation(rs)));
        hits.addAll(jdbc.query(USER_SQL, (rs, rowNum) -> mapUser(rs)));
        List<JsonNode> documents = new ArrayList<>(hits.size());
        for (SearchHit hit : hits) {
            documents.add(toDocument(hit));
        }
        return documents;
    }

    private SearchHit mapTask(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        return SearchHit.builder()
                .id("task:" + id)
                .type("task")
                .title(nvl(rs.getString("title")))
                .content(nvl(rs.getString("content")))
                .url("/tasks?focus=" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .classId(nullableLong(rs, "class_id"))
                .status(rs.getString("status"))
                .build();
    }

    private SearchHit mapSubmission(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String fileName = nvl(rs.getString("file_name"));
        return SearchHit.builder()
                .id("submission:" + id)
                .type("submission")
                .title(fileName)
                .content(fileName)
                .url("/submissions?focus=" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .studentId(nullableLong(rs, "student_id"))
                .status(rs.getString("parse_status"))
                .build();
    }

    private SearchHit mapEvaluation(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String taskTitle = nvl(rs.getString("task_title"));
        String studentName = nvl(rs.getString("student_name"));
        return SearchHit.builder()
                .id("evaluation:" + id)
                .type("evaluation")
                .title(studentName.isEmpty() ? taskTitle : taskTitle + " - " + studentName)
                .content(nvl(rs.getString("content")))
                .url("/evaluations/" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .studentId(nullableLong(rs, "student_id"))
                .status(rs.getString("status"))
                .build();
    }

    private SearchHit mapUser(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String username = nvl(rs.getString("username"));
        return SearchHit.builder()
                .id("user:" + id)
                .type("user")
                .title(nvl(rs.getString("real_name")))
                .content(username + " " + nvl(rs.getString("real_name")))
                .url("/modules?group=admin&child=users&focus=" + id)
                .build();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}
