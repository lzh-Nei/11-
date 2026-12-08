package com.aies.search;

import com.aies.security.LoginPrincipal;
import com.aies.security.PrincipalUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MySQL 全文检索降级实现（本地无 ES 时的默认链路）。
 *
 * <p>倒排索引复用 MySQL 8 ngram 全文索引：{@code MATCH(col) AGAINST (? IN NATURAL LANGUAGE MODE)}。
 * 相关性得分由 MySQL 的 MATCH 得分近似承担 BM25（未实现真正的 BM25 权重归一，
 * 只是把 MySQL 内置 TF-IDF 相关性作为排序分）。四类数据通过 UNION ALL 合成一张结果表，
 * 再统一按 {@code score DESC, uid DESC} 排序；命中集通常很小，排序成本可接受。</p>
 *
 * <p>分页采用 search_after 语义（避免 OFFSET 深分页）：游标 = Base64("score|uid")，
 * 下一页条件 {@code score < ? OR (score = ? AND uid < ?)}。关键词为中文单字/单字符时
 * ngram（默认 2-gram）无法命中，回退 LIKE 包含匹配并给固定分 0.5。</p>
 *
 * <p>可见性在 SQL 内裁剪：ADMIN 全量；TEACHER 仅本人任务及其提交/评价；STUDENT 仅
 * PUBLISHED 本班任务与本人提交/评价。user 类型仅 ADMIN 可见（避免教师/学生出现无效跳转）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "search.es.enabled", havingValue = "false", matchIfMissing = true)
public class MysqlSearchService implements SearchService {

    private static final String ENGINE = "mysql";
    private static final String TYPE_ALL = "all";
    private static final String TYPE_TASK = "task";
    private static final String TYPE_SUBMISSION = "submission";
    private static final String TYPE_EVALUATION = "evaluation";
    private static final String TYPE_USER = "user";
    private static final String ROLE_ADMIN = "ADMIN";
    private static final String ROLE_TEACHER = "TEACHER";
    private static final String ROLE_STUDENT = "STUDENT";
    private static final double LIKE_SCORE = 0.5;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 50;
    private static final int DEFAULT_SUGGEST_LIMIT = 8;
    private static final int MAX_SUGGEST_LIMIT = 20;

    /** UNION 结果列（顺序需与各分支 SELECT 一致） */
    private static final String RESULT_COLUMNS = "uid, type, id, title, content, score, "
            + "class_name, task_title, student_name, status, total_score";

    private static final String LIKE_ESCAPE = " ESCAPE '\\\\'";

    private final JdbcTemplate jdbc;

    @Override
    public SearchPage search(String q, String type, int size, String cursor) {
        long start = System.nanoTime();
        String keyword = q == null ? "" : q.trim();
        if (keyword.isEmpty()) {
            return emptySearchPage(start);
        }
        int limit = clampSize(size);
        String normalizedType = normalizeType(type);
        LoginPrincipal principal = PrincipalUtils.current();
        String role = principal.role();
        boolean naturalMode = keyword.codePointCount(0, keyword.length()) >= 2;
        String containsPattern = "%" + escapeLike(keyword) + "%";

        List<String> branches = new ArrayList<>();
        List<Object> branchParams = new ArrayList<>();
        if (includes(normalizedType, TYPE_TASK)) {
            appendTaskBranch(branches, branchParams, naturalMode, keyword, containsPattern,
                    role, principal.userId());
        }
        if (includes(normalizedType, TYPE_SUBMISSION)) {
            appendSubmissionBranch(branches, branchParams, naturalMode, keyword, containsPattern,
                    role, principal.userId());
        }
        if (includes(normalizedType, TYPE_EVALUATION)) {
            appendEvaluationBranch(branches, branchParams, naturalMode, keyword, containsPattern,
                    role, principal.userId());
        }
        // user 类型仅 ADMIN 可见：教师/学生即使显式传 type=user 也返回空
        if (includes(normalizedType, TYPE_USER) && ROLE_ADMIN.equals(role)) {
            appendUserBranch(branches, branchParams, naturalMode, keyword, containsPattern);
        }
        if (branches.isEmpty()) {
            return emptySearchPage(start);
        }

        String union = String.join(" UNION ALL ", branches);
        long total = countTotal(union, branchParams);

        StringBuilder pageSql = new StringBuilder("SELECT ").append(RESULT_COLUMNS)
                .append(" FROM (").append(union).append(") u");
        List<Object> pageParams = new ArrayList<>(branchParams);
        Cursor decoded = decodeCursor(cursor);
        if (decoded != null) {
            pageSql.append(" WHERE (u.score < ? OR (u.score = ? AND u.uid < ?))");
            pageParams.add(decoded.score());
            pageParams.add(decoded.score());
            pageParams.add(decoded.uid());
        }
        pageSql.append(" ORDER BY u.score DESC, u.uid DESC LIMIT ?");
        // 多取 1 条判断是否还有下一页，避免 nextCursor 指向空尾页
        pageParams.add(limit + 1);

        List<SearchHit> rows = jdbc.query(pageSql.toString(),
                (rs, rowNum) -> mapHit(rs, keyword), pageParams.toArray());
        boolean hasMore = rows.size() > limit;
        List<SearchHit> records = hasMore ? new ArrayList<>(rows.subList(0, limit)) : rows;

        String nextCursor = null;
        if (hasMore && !records.isEmpty()) {
            SearchHit last = records.get(records.size() - 1);
            nextCursor = encodeCursor(last.getScore(), last.getId());
        }
        return SearchPage.builder()
                .records(records)
                .total(total)
                .nextCursor(nextCursor)
                .tookMs(elapsedMs(start))
                .engine(ENGINE)
                .build();
    }

    @Override
    public SuggestPage suggest(String q, int limit) {
        long start = System.nanoTime();
        String keyword = q == null ? "" : q.trim();
        if (keyword.isEmpty()) {
            return emptySuggestPage(start);
        }
        int max = clampSuggestLimit(limit);
        LoginPrincipal principal = PrincipalUtils.current();
        String role = principal.role();
        String prefixPattern = escapeLike(keyword) + "%";

        List<String> branches = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        appendTaskSuggest(branches, params, prefixPattern, role, principal.userId());
        appendSubmissionSuggest(branches, params, prefixPattern, role, principal.userId());
        appendEvaluationSuggest(branches, params, prefixPattern, role, principal.userId());
        if (ROLE_ADMIN.equals(role)) {
            appendUserSuggest(branches, params, prefixPattern);
        }
        if (branches.isEmpty()) {
            return emptySuggestPage(start);
        }

        String sql = "SELECT text, type, COUNT(*) AS cnt, MIN(url) AS url FROM ("
                + String.join(" UNION ALL ", branches) + ") s "
                + "GROUP BY text, type ORDER BY cnt DESC, text ASC LIMIT ?";
        params.add(max);
        List<Suggestion> records = jdbc.query(sql, (rs, rowNum) -> Suggestion.builder()
                .text(rs.getString("text"))
                .type(rs.getString("type"))
                .count(rs.getLong("cnt"))
                .url(rs.getString("url"))
                .build(), params.toArray());
        return SuggestPage.builder()
                .records(records)
                .tookMs(elapsedMs(start))
                .engine(ENGINE)
                .build();
    }

    // ------------------------------------------------------------------ 查询分支

    private void appendTaskBranch(List<String> branches, List<Object> params, boolean naturalMode,
                                  String keyword, String containsPattern, String role, long userId) {
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT CONCAT('task:', t.id) AS uid, 'task' AS type, t.id AS id, ")
                .append("t.title AS title, COALESCE(t.description, '') AS content, ");
        if (naturalMode) {
            // 标题加权：课件《Web 全文检索》fields boost=2 —— 任务名命中优先于描述命中
            sql.append("(MATCH(t.title) AGAINST (? IN NATURAL LANGUAGE MODE) * 2 ")
                    .append("+ MATCH(t.title, t.description) AGAINST (? IN NATURAL LANGUAGE MODE)) AS score, ");
            params.add(keyword);
            params.add(keyword);
        } else {
            sql.append(LIKE_SCORE).append(" AS score, ");
        }
        sql.append("c.class_name AS class_name, NULL AS task_title, NULL AS student_name, ")
                .append("t.status AS status, NULL AS total_score ")
                .append("FROM task t LEFT JOIN `class` c ON c.id = t.class_id WHERE ");
        appendTextFilter(sql, params, naturalMode, "t.title", "t.description", containsPattern, keyword);
        if (ROLE_TEACHER.equals(role)) {
            sql.append(" AND t.teacher_id = ?");
            params.add(userId);
        } else if (!ROLE_ADMIN.equals(role)) {
            sql.append(" AND t.status = 'PUBLISHED' AND t.class_id = ")
                    .append("(SELECT class_id FROM sys_user WHERE id = ?)");
            params.add(userId);
        }
        branches.add(sql.toString());
    }

    private void appendSubmissionBranch(List<String> branches, List<Object> params,
                                        boolean naturalMode, String keyword, String containsPattern,
                                        String role, long userId) {
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT CONCAT('submission:', s.id) AS uid, 'submission' AS type, s.id AS id, ")
                .append("s.file_name AS title, s.file_name AS content, ");
        if (naturalMode) {
            sql.append("MATCH(s.file_name) AGAINST (? IN NATURAL LANGUAGE MODE) AS score, ");
            params.add(keyword);
        } else {
            sql.append(LIKE_SCORE).append(" AS score, ");
        }
        sql.append("c.class_name AS class_name, t.title AS task_title, ")
                .append("u.real_name AS student_name, s.parse_status AS status, ")
                .append("NULL AS total_score ")
                .append("FROM submission s JOIN task t ON t.id = s.task_id ")
                .append("LEFT JOIN `class` c ON c.id = t.class_id ")
                .append("LEFT JOIN sys_user u ON u.id = s.student_id WHERE ");
        appendTextFilter(sql, params, naturalMode, "s.file_name", null, containsPattern, keyword);
        if (ROLE_TEACHER.equals(role)) {
            sql.append(" AND t.teacher_id = ?");
            params.add(userId);
        } else if (!ROLE_ADMIN.equals(role)) {
            sql.append(" AND s.student_id = ?");
            params.add(userId);
        }
        branches.add(sql.toString());
    }

    private void appendEvaluationBranch(List<String> branches, List<Object> params,
                                        boolean naturalMode, String keyword, String containsPattern,
                                        String role, long userId) {
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT CONCAT('evaluation:', er.id) AS uid, 'evaluation' AS type, er.id AS id, ")
                .append("CONCAT(t.title, ' - ', COALESCE(u.real_name, '未知学生')) AS title, ")
                .append("COALESCE(er.ai_comment, '') AS content, ");
        if (naturalMode) {
            sql.append("MATCH(er.ai_comment) AGAINST (? IN NATURAL LANGUAGE MODE) AS score, ");
            params.add(keyword);
        } else {
            sql.append(LIKE_SCORE).append(" AS score, ");
        }
        sql.append("c.class_name AS class_name, t.title AS task_title, ")
                .append("u.real_name AS student_name, er.status AS status, ")
                .append("CAST(er.total_score AS CHAR) COLLATE utf8mb4_unicode_ci AS total_score ")
                .append("FROM evaluation_result er ")
                .append("JOIN submission s ON s.id = er.submission_id ")
                .append("JOIN task t ON t.id = s.task_id ")
                .append("LEFT JOIN `class` c ON c.id = t.class_id ")
                .append("LEFT JOIN sys_user u ON u.id = s.student_id WHERE ");
        appendTextFilter(sql, params, naturalMode, "er.ai_comment", null, containsPattern, keyword);
        if (ROLE_TEACHER.equals(role)) {
            sql.append(" AND t.teacher_id = ?");
            params.add(userId);
        } else if (!ROLE_ADMIN.equals(role)) {
            sql.append(" AND s.student_id = ?");
            params.add(userId);
        }
        branches.add(sql.toString());
    }

    private void appendUserBranch(List<String> branches, List<Object> params, boolean naturalMode,
                                  String keyword, String containsPattern) {
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT CONCAT('user:', u.id) AS uid, 'user' AS type, u.id AS id, ")
                .append("u.real_name AS title, CONCAT(u.username, ' ', u.real_name) AS content, ");
        if (naturalMode) {
            sql.append("MATCH(u.username, u.real_name) AGAINST (? IN NATURAL LANGUAGE MODE) AS score, ");
            params.add(keyword);
        } else {
            sql.append(LIKE_SCORE).append(" AS score, ");
        }
        sql.append("c.class_name AS class_name, NULL AS task_title, u.real_name AS student_name, ")
                .append("CAST(u.status AS CHAR) COLLATE utf8mb4_unicode_ci AS status, NULL AS total_score ")
                .append("FROM sys_user u LEFT JOIN `class` c ON c.id = u.class_id WHERE ");
        appendTextFilter(sql, params, naturalMode, "u.username", "u.real_name", containsPattern, keyword);
        branches.add(sql.toString());
    }

    /**
     * 文本过滤条件：全文模式使用 MATCH，短关键词回退 LIKE（%/_/\\ 已转义，配合 ESCAPE）。
     */
    private void appendTextFilter(StringBuilder sql, List<Object> params, boolean naturalMode,
                                  String column, String secondColumn, String containsPattern,
                                  String keyword) {
        if (naturalMode) {
            String columns = secondColumn == null ? column : column + ", " + secondColumn;
            sql.append("MATCH(").append(columns).append(") AGAINST (? IN NATURAL LANGUAGE MODE) > 0");
            params.add(keyword);
            return;
        }
        if (secondColumn == null) {
            sql.append(column).append(" LIKE ?").append(LIKE_ESCAPE);
            params.add(containsPattern);
            return;
        }
        sql.append('(').append(column).append(" LIKE ?").append(LIKE_ESCAPE)
                .append(" OR ").append(secondColumn).append(" LIKE ?").append(LIKE_ESCAPE).append(')');
        params.add(containsPattern);
        params.add(containsPattern);
    }

    // ------------------------------------------------------------------ 搜索建议分支

    private void appendTaskSuggest(List<String> branches, List<Object> params, String prefix,
                                   String role, long userId) {
        StringBuilder sql = new StringBuilder("SELECT t.title AS text, 'task' AS type, ")
                .append("CONCAT('/tasks?focus=', t.id) AS url FROM task t WHERE t.title LIKE ?")
                .append(LIKE_ESCAPE);
        params.add(prefix);
        appendSuggestVisibility(sql, params, role, userId, "t.teacher_id",
                "t.status = 'PUBLISHED' AND t.class_id = (SELECT class_id FROM sys_user WHERE id = ?)");
        branches.add(sql.toString());
    }

    private void appendSubmissionSuggest(List<String> branches, List<Object> params, String prefix,
                                         String role, long userId) {
        StringBuilder sql = new StringBuilder("SELECT s.file_name AS text, 'submission' AS type, ")
                .append("CONCAT('/submissions?focus=', s.id) AS url ")
                .append("FROM submission s JOIN task t ON t.id = s.task_id ")
                .append("WHERE s.file_name LIKE ?").append(LIKE_ESCAPE);
        params.add(prefix);
        if (ROLE_TEACHER.equals(role)) {
            sql.append(" AND t.teacher_id = ?");
            params.add(userId);
        } else if (!ROLE_ADMIN.equals(role)) {
            sql.append(" AND s.student_id = ?");
            params.add(userId);
        }
        branches.add(sql.toString());
    }

    private void appendEvaluationSuggest(List<String> branches, List<Object> params, String prefix,
                                         String role, long userId) {
        StringBuilder sql = new StringBuilder("SELECT t.title AS text, 'evaluation' AS type, ")
                .append("CONCAT('/evaluations/', er.id) AS url ")
                .append("FROM evaluation_result er ")
                .append("JOIN submission s ON s.id = er.submission_id ")
                .append("JOIN task t ON t.id = s.task_id WHERE t.title LIKE ?").append(LIKE_ESCAPE);
        params.add(prefix);
        if (ROLE_TEACHER.equals(role)) {
            sql.append(" AND t.teacher_id = ?");
            params.add(userId);
        } else if (!ROLE_ADMIN.equals(role)) {
            sql.append(" AND s.student_id = ?");
            params.add(userId);
        }
        branches.add(sql.toString());
    }

    private void appendUserSuggest(List<String> branches, List<Object> params, String prefix) {
        StringBuilder sql = new StringBuilder("SELECT u.real_name AS text, 'user' AS type, ")
                .append("CONCAT('/modules?group=admin&child=users&focus=', u.id) AS url ")
                .append("FROM sys_user u WHERE (u.real_name LIKE ?").append(LIKE_ESCAPE)
                .append(" OR u.username LIKE ?").append(LIKE_ESCAPE).append(')');
        params.add(prefix);
        params.add(prefix);
        branches.add(sql.toString());
    }

    private void appendSuggestVisibility(StringBuilder sql, List<Object> params, String role,
                                         long userId, String teacherColumn, String studentCondition) {
        if (ROLE_TEACHER.equals(role)) {
            sql.append(" AND ").append(teacherColumn).append(" = ?");
            params.add(userId);
        } else if (!ROLE_ADMIN.equals(role)) {
            sql.append(" AND ").append(studentCondition);
            params.add(userId);
        }
    }

    // ------------------------------------------------------------------ 结果映射 / 工具

    private SearchHit mapHit(java.sql.ResultSet rs, String keyword) throws java.sql.SQLException {
        long id = rs.getLong("id");
        String type = rs.getString("type");
        String content = rs.getString("content");
        Map<String, Object> meta = new LinkedHashMap<>();
        putIfPresent(meta, "className", rs.getString("class_name"));
        putIfPresent(meta, "taskTitle", rs.getString("task_title"));
        putIfPresent(meta, "studentName", rs.getString("student_name"));
        putIfPresent(meta, "status", rs.getString("status"));
        Object totalScore = rs.getObject("total_score");
        if (totalScore != null) {
            meta.put("totalScore", totalScore);
        }
        return SearchHit.builder()
                .id(type + ":" + id)
                .type(type)
                .title(nvl(rs.getString("title")))
                .snippet(SearchSnippets.build(content, keyword))
                .url(urlOf(type, id))
                .score(rs.getDouble("score"))
                .meta(meta)
                .build();
    }

    private long countTotal(String union, List<Object> params) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM (" + union + ") u",
                Long.class, params.toArray());
        return total == null ? 0 : total;
    }

    private static boolean includes(String type, String candidate) {
        return TYPE_ALL.equals(type) || candidate.equals(type);
    }

    private static String normalizeType(String type) {
        if (type == null) {
            return TYPE_ALL;
        }
        String value = type.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (value) {
            case TYPE_TASK, TYPE_SUBMISSION, TYPE_EVALUATION, TYPE_USER -> value;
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

    private static String urlOf(String type, long id) {
        return switch (type) {
            case TYPE_TASK -> "/tasks?focus=" + id;
            case TYPE_SUBMISSION -> "/submissions?focus=" + id;
            case TYPE_EVALUATION -> "/evaluations/" + id;
            case TYPE_USER -> "/modules?group=admin&child=users&focus=" + id;
            default -> "";
        };
    }

    /** LIKE 元字符转义（参数化之外再转义 % _ \\），SQL 侧配合 ESCAPE '\\' */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static void putIfPresent(Map<String, Object> meta, String key, Object value) {
        if (value != null && !(value instanceof String text && text.isBlank())) {
            meta.put(key, value);
        }
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static String encodeCursor(double score, String uid) {
        String raw = Double.toString(score) + "|" + uid;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int split = raw.indexOf('|');
            if (split <= 0) {
                return null;
            }
            return new Cursor(Double.parseDouble(raw.substring(0, split)), raw.substring(split + 1));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private SearchPage emptySearchPage(long start) {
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

    /** search_after 游标（score + uid） */
    private record Cursor(double score, String uid) {
    }
}
