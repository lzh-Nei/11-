package com.aies.search;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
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

    /** 任务以更新时间为增量水位，提交记录则按创建时间读取。 */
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

    /** 四类实体的全量/增量 SQL 与行映射，统一驱动全量重建与增量轮询 */
    private static final List<EntitySpec> ENTITIES = List.of(
            new EntitySpec(TASK_SQL, TASK_INC_SQL, (rs, rowNum) -> mapTask(rs)),
            new EntitySpec(SUBMISSION_SQL, SUBMISSION_INC_SQL, (rs, rowNum) -> mapSubmission(rs)),
            new EntitySpec(EVALUATION_SQL, EVALUATION_INC_SQL, (rs, rowNum) -> mapEvaluation(rs)),
            new EntitySpec(USER_SQL, USER_INC_SQL, (rs, rowNum) -> mapUser(rs)));

    /**
     * 一类可检索实体的同步描述：全量 SQL、增量 SQL 与结果行映射。
     *
     * @param baseSql 全量 SQL
     * @param incSql  增量 SQL
     * @param mapper  结果行映射
     */
    private record EntitySpec(String baseSql, String incSql, RowMapper<SearchDocument> mapper) {
    }

    private final SearchProperties properties;
    private final EsSearchGateway gateway;
    private final JdbcTemplate jdbc;
    private final TaskExecutor reindexExecutor;

    public SearchIndexSyncService(SearchProperties properties, EsSearchGateway gateway, JdbcTemplate jdbc,
            @Qualifier("searchReindexExecutor") TaskExecutor reindexExecutor) {
        this.properties = properties;
        this.gateway = gateway;
        this.jdbc = jdbc;
        this.reindexExecutor = reindexExecutor;
    }

    /** 索引已知文档 uid（type:id），用于增量轮询时移除库内已删除的行 */
    private final Set<String> knownIds = ConcurrentHashMap.newKeySet();

    /** 增量水位：早于该时间写入库的行视为已同步；EPOCH 表示尚未完成全量重建 */
    private volatile Instant watermark = Instant.EPOCH;

    private final AtomicBoolean reindexing = new AtomicBoolean();
    private volatile Instant lastAudit = Instant.now();
    private org.springframework.data.redis.core.StringRedisTemplate redis;

    @org.springframework.beans.factory.annotation.Autowired
    void setRedis(org.springframework.data.redis.core.StringRedisTemplate template) {
        redis = template;
    }

    @Override
    public void run(ApplicationArguments args) {
        reindexExecutor.execute(this::incrementalSync);
    }

    /** 定时增量同步；尚未全量重建成功时（ES 启动较慢）每个周期重试一次重建 */
    @Scheduled(fixedDelayString = "${search.sync-ms:30000}",
            initialDelayString = "${search.sync-ms:30000}")
    public void incrementalSync() {
        if (redis == null) {
            synchronizeIndex();
            return;
        }
        String key = "aies:search:v2:sync";
        String token = java.util.UUID.randomUUID().toString();
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, token, java.time.Duration.ofMinutes(3)))) {
            try {
                synchronizeIndex();
            } finally {
                var release = new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                        "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1]) else return 0 end",
                        Long.class);
                redis.execute(release, List.of(key), token);
            }
        }
    }

    private void synchronizeIndex() {
        // 水位还是初始值（EPOCH），说明全量重建还没成功，先重试重建
        if (watermark.equals(Instant.EPOCH) || lastAudit.plusSeconds(120).isBefore(Instant.now())) {
            reindexAll();
            return;
        }
        // 正在全量重建中，跳过本轮，避免并发写
        if (reindexing.get()) {
            return;
        }
        Instant cycleStart = Instant.now();
        // 回看窗口：往前多取一点时间，覆盖"事务提交时间"和"上次轮询时间"之间的缝隙，防漏数据
        Instant since = watermark.minusSeconds(Math.max(properties.getOverlapSeconds(), 0));
        try {
            // 四类实体各做一次增量同步
            for (EntitySpec entity : ENTITIES) {
                syncChanged(entity.incSql(), since, entity.mapper());
            }
            // 同步完再清一遍已删除的行
            removeDeleted();
            // 把水位推进到本轮开始时间
            watermark = cycleStart;
        } catch (Exception ex) {
            log.warn("ES 增量同步失败: {}", ex.getMessage());
        }
    }

    /** 全量重建索引并刷新增量水位与已知文档集合；失败留待下一轮轮询重试 */
    private void reindexAll() {
        // 原子标记：防止并发触发多次全量重建
        if (!reindexing.compareAndSet(false, true)) {
            return;
        }
        long start = System.nanoTime();
        Instant startedAt = Instant.now();
        try {
            // 第 1 步：从数据库一次性查出四类全部数据
            List<SearchDocument> documents = loadAllDocuments();
            var indexed = new java.util.HashMap<>(gateway.snapshot());
            List<SearchDocument> changed = new ArrayList<>();
            for (SearchDocument doc : documents) {
                if (!doc.equals(indexed.remove(doc.getUid()))) {
                    changed.add(doc);
                }
            }
            bulkAll(changed);
            for (String orphan : indexed.keySet()) {
                gateway.delete(orphan);
            }
            lastAudit = startedAt;
            // 记录索引里"已知有哪些文档"，供后续删除清理时对比
            knownIds.clear();
            for (SearchDocument document : documents) {
                knownIds.add(document.getUid());
            }
            // 把水位设到重建开始时刻，之后只增量同步这之后的变更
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

    /** 单类实体增量同步：查出变更行 → 记入已知集合 → 批量写 ES */
    private void syncChanged(String sql, Instant since, RowMapper<SearchDocument> mapper)
            throws IOException {
        List<SearchDocument> documents = jdbc.query(sql, mapper, Timestamp.from(since));
        if (documents.isEmpty()) {
            return;
        }
        for (SearchDocument document : documents) {
            knownIds.add(document.getUid());
        }
        bulkAll(documents);
        log.info("ES 增量同步 docs={}", documents.size());
    }

    private void bulkAll(List<SearchDocument> documents) throws IOException {
        for (int i = 0; i < documents.size(); i += BULK_BATCH) {
            gateway.bulk(documents.subList(i, Math.min(i + BULK_BATCH, documents.size())));
        }
    }

    /** 对比库内现存主键与索引已知集合，移除已删除行的文档 */
    private void removeDeleted() throws IOException {
        // 一次 UNION 查出数据库里当前所有现存主键（type:id）
        Set<String> current = new HashSet<>();
        jdbc.query(ALL_IDS_SQL, rs -> {
            current.add(rs.getString("entity_type") + ":" + rs.getLong("id"));
        });
        // 索引里"有"但数据库"没有"的，就是已被删除的行，从 ES 删掉
        for (String uid : new ArrayList<>(knownIds)) {
            if (!current.contains(uid)) {
                gateway.delete(uid);
                knownIds.remove(uid);
                log.info("ES 移除已删除文档 uid={}", uid);
            }
        }
    }

    // ------------------------------------------------------------------ 文档装配

    private List<SearchDocument> loadAllDocuments() {
        List<SearchDocument> documents = new ArrayList<>();
        for (EntitySpec entity : ENTITIES) {
            documents.addAll(jdbc.query(entity.baseSql(), entity.mapper()));
        }
        return documents;
    }

    private static SearchDocument mapTask(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        return base(id, "task")
                .title(nvl(rs.getString("title")))
                .content(nvl(rs.getString("content")))
                .url("/tasks?focus=" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .classId(nullableLong(rs, "class_id"))
                .status(rs.getString("status"))
                .build();
    }

    private static SearchDocument mapSubmission(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String fileName = nvl(rs.getString("file_name"));
        return base(id, "submission")
                .title(fileName)
                .content(fileName)
                .url("/submissions?focus=" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .studentId(nullableLong(rs, "student_id"))
                .status(rs.getString("parse_status"))
                .build();
    }

    private static SearchDocument mapEvaluation(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String taskTitle = nvl(rs.getString("task_title"));
        String studentName = nvl(rs.getString("student_name"));
        return base(id, "evaluation")
                .title(studentName.isEmpty() ? taskTitle : taskTitle + " - " + studentName)
                .content(nvl(rs.getString("content")))
                .url("/evaluations/" + id)
                .ownerId(nullableLong(rs, "teacher_id"))
                .studentId(nullableLong(rs, "student_id"))
                .status(rs.getString("status"))
                .build();
    }

    private static SearchDocument mapUser(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String username = nvl(rs.getString("username"));
        return base(id, "user")
                .title(nvl(rs.getString("real_name")))
                .content(username + " " + nvl(rs.getString("real_name")))
                .url("/modules?group=admin&child=users&focus=" + id)
                .build();
    }

    private static SearchDocument.SearchDocumentBuilder base(long id, String type) {
        return SearchDocument.builder()
                .uid(type + ":" + id)
                .entityType(type)
                .entityId(String.valueOf(id));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}
