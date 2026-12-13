package com.aies.service;

import com.aies.common.RedisKeys;
import com.aies.common.ReportCacheEvictEvent;
import com.aies.entity.EvaluationHistory;
import com.aies.entity.EvaluationResult;
import com.aies.entity.Submission;
import com.aies.entity.Task;
import com.aies.mapper.EvaluationHistoryMapper;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.UserMapper;
import com.aies.model.ClassStudentCount;
import com.aies.model.ReportOverviewDTO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

/**
 * 报表查询服务（UC-25，C1 v1.0 D-36 裁决版）。
 *
 * <p>数据口径（LLD §五）：仅取 evaluation_result 当前值；FAILED 计入提交率分母、
 * 不计入均分；分差分布=history 最新教师版本（TEACHER_REVIEW/RE_EVALUATE）−
 * 最新 AI_INITIAL 版本。聚合在内存完成（班级级数据量级，等价 LLD SQL 口径）。</p>
 *
 * <p>缓存（D-36 双保险）：teacher/me 两 scope，key=report:overview:{scope}:{userId}，
 * TTL 10min 兜底 + 落库侧 ReportCacheEvictEvent 主动失效（AFTER_COMMIT 监听，
 * 事务提交成功才删——杜绝"删缓存但落库回滚→旧值回填"错序）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportQueryService {

    /** 缓存 scope：教师/本人（键名 report:overview:{scope}:{userId}） */
    static final String SCOPE_TEACHER = "teacher";
    static final String SCOPE_ME = "me";
    static final Duration DEFAULT_CACHE_TTL = Duration.ofMinutes(10);
    /** result 计入均分/分布的状态集（FAILED/PENDING 排除） */
    static final List<String> SCORED_STATUS = List.of("AI_DONE", "REVIEWED");
    /** 全量失效时的 SCAN 单批条数（避免一次性拉全库键） */
    private static final int SCAN_BATCH = 500;

    private final TaskMapper taskMapper;
    private final SubmissionMapper submissionMapper;
    private final EvaluationResultMapper evaluationResultMapper;
    private final EvaluationHistoryMapper evaluationHistoryMapper;
    private final UserMapper userMapper;
    private final SysConfigService sysConfigService;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    /** 教师四图聚合（任教任务范围）。 */
    public ReportOverviewDTO overviewForTeacher(long teacherId) {
        return cached(SCOPE_TEACHER, teacherId, () -> {
            List<Task> tasks = taskMapper.selectList(
                    new LambdaQueryWrapper<Task>().eq(Task::getTeacherId, teacherId));
            if (tasks.isEmpty()) {
                return ReportOverviewDTO.empty();
            }
            List<Submission> subs = submissionMapper.selectList(
                    new LambdaQueryWrapper<Submission>().in(Submission::getTaskId, taskIds(tasks)));
            Map<Long, Integer> expectedByClass = expectedByClass(tasks);
            return aggregate(tasks, subs,
                    task -> task.getClassId() == null ? 0
                            : expectedByClass.getOrDefault(task.getClassId(), 0));
        });
    }

    /** 学生个人四图聚合（仅本人提交，/me 端点设计层消除 studentId 暴露——D-36 双重点赞口径）。 */
    public ReportOverviewDTO overviewForMe(long studentId) {
        return cached(SCOPE_ME, studentId, () -> {
            List<Submission> subs = submissionMapper.selectList(
                    new LambdaQueryWrapper<Submission>().eq(Submission::getStudentId, studentId));
            if (subs.isEmpty()) {
                return ReportOverviewDTO.empty();
            }
            List<Long> taskIds = subs.stream().map(Submission::getTaskId).distinct().toList();
            List<Task> tasks = taskMapper.selectBatchIds(taskIds);
            // 学生视角仅统计本人：每个任务应交人数=1
            return aggregate(tasks, subs, task -> 1);
        });
    }

    /** 教师 scope 强制刷新（UC-30 对标）：删除缓存，下次查询重建。 */
    public void refreshTeacher(long teacherId) {
        evict(SCOPE_TEACHER, teacherId);
    }

    /** 学生本人 scope 强制刷新（UC-30 对标）。 */
    public void refreshMe(long studentId) {
        evict(SCOPE_ME, studentId);
    }

    private void evict(String scope, long userId) {
        redis.delete(RedisKeys.reportOverview(scope, userId));
        log.info("报表缓存已强制失效: scope={} userId={}", scope, userId);
    }

    /**
     * 清空全部报表缓存（系统参数变更后调用）。
     *
     * <p>用 SCAN 游标分批删除：{@code KEYS} 是 O(N) 全库遍历且阻塞单线程 Redis，
     * 报表缓存键随用户量线性增长时会把整实例卡住。</p>
     */
    public void evictAll() {
        List<String> batch = new ArrayList<>(SCAN_BATCH);
        long removed = 0;
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions()
                .match(RedisKeys.REPORT_OVERVIEW + "*").count(SCAN_BATCH).build())) {
            while (cursor.hasNext()) {
                batch.add(cursor.next());
                if (batch.size() >= SCAN_BATCH) {
                    redis.delete(batch);
                    removed += batch.size();
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) {
            redis.delete(batch);
            removed += batch.size();
        }
        log.info("报表缓存已全量失效: keys={}", removed);
    }

    /**
     * 失效事件监听（AFTER_COMMIT：事务提交成功才失效，防删了缓存落库回滚→旧值回填）。
     * 盲点1防御（PM预警三坑之一）：afterCommit 阶段删 Redis 失败时 DB 已提交，
     * 异常必须吞噬（try-catch+日志），靠 TTL 10min 兜底——不允许传播回主流程
     * （否则调用方收到异常但数据实际已变更）。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCacheEvict(ReportCacheEvictEvent event) {
        try {
            redis.delete(RedisKeys.reportOverview(SCOPE_ME, event.studentId()));
            Task task = taskMapper.selectById(event.taskId());
            if (task != null && task.getTeacherId() != null) {
                redis.delete(RedisKeys.reportOverview(SCOPE_TEACHER, task.getTeacherId()));
            }
            log.info("报表缓存事件失效完成: taskId={} studentId={}", event.taskId(), event.studentId());
        } catch (Exception e) {
            log.warn("报表缓存事件失效失败（TTL 10min 兜底收敛）: taskId={} studentId={} err={}",
                    event.taskId(), event.studentId(), e.getMessage());
        }
    }

    private interface DtoBuilder {
        ReportOverviewDTO build();
    }

    private ReportOverviewDTO cached(String scope, long userId, DtoBuilder builder) {
        String key = RedisKeys.reportOverview(scope, userId);
        String cached = redis.opsForValue().get(key);
        if (cached != null) {
            try {
                return objectMapper.readValue(cached, ReportOverviewDTO.class);
            } catch (Exception e) {
                log.warn("报表缓存反序列化失败，重建: key={} err={}", key, e.getMessage());
            }
        }
        ReportOverviewDTO dto = builder.build();
        try {
            int ttlMinutes = sysConfigService.getInt(
                    SysConfigService.KEY_REPORT_CACHE_TTL_MINUTES,
                    (int) DEFAULT_CACHE_TTL.toMinutes());
            redis.opsForValue().set(key, objectMapper.writeValueAsString(dto),
                    Duration.ofMinutes(ttlMinutes));
        } catch (Exception e) {
            log.warn("报表缓存写入失败（TTL 兜底不受影响）: key={} err={}", key, e.getMessage());
        }
        return dto;
    }

    /** 班级应交学生数（role=STUDENT 且启用；无班级任务不入分母）。 */
    private Map<Long, Integer> expectedByClass(List<Task> tasks) {
        List<Long> classIds = tasks.stream().map(Task::getClassId)
                .filter(Objects::nonNull).distinct().toList();
        if (classIds.isEmpty()) {
            return Map.of();
        }
        return userMapper.countStudentsByClassIds(classIds).stream()
                .filter(row -> row.getClassId() != null)
                .collect(Collectors.toMap(ClassStudentCount::getClassId,
                        ClassStudentCount::getStudentCount, (a, b) -> a));
    }

    /** 四图聚合核心（内存等价 LLD SQL 口径）。 */
    private ReportOverviewDTO aggregate(List<Task> tasks, List<Submission> subs,
                                        ToIntFunction<Task> expectedResolver) {
        List<Long> subIds = subs.stream().map(Submission::getId).toList();
        Map<Long, EvaluationResult> resultMap = loadResults(subIds);
        Map<Long, List<Submission>> subsByTask = subs.stream()
                .filter(s -> s.getTaskId() != null)
                .collect(Collectors.groupingBy(Submission::getTaskId));

        List<ReportOverviewDTO.TaskStat> taskStats = buildTaskStats(tasks, subsByTask, resultMap,
                expectedResolver);
        List<BigDecimal> scores = resultMap.values().stream()
                .filter(r -> SCORED_STATUS.contains(r.getStatus()) && r.getTotalScore() != null)
                .map(EvaluationResult::getTotalScore).toList();
        return new ReportOverviewDTO(taskStats, buildScoreDist(scores), buildRadar(resultMap),
                buildGapDist(subIds));
    }

    /** 批量取提交对应的评价当前值（无提交时返回空表）。 */
    private Map<Long, EvaluationResult> loadResults(List<Long> subIds) {
        if (subIds.isEmpty()) {
            return Map.of();
        }
        return evaluationResultMapper.selectList(
                        new LambdaQueryWrapper<EvaluationResult>()
                                .in(EvaluationResult::getSubmissionId, subIds))
                .stream()
                .collect(Collectors.toMap(EvaluationResult::getSubmissionId, r -> r, (a, b) -> a));
    }

    /** 图1 任务级统计：submitted=提交记录数；rate=去重提交学生数/应交学生数（无应交=0）。 */
    private List<ReportOverviewDTO.TaskStat> buildTaskStats(List<Task> tasks,
                                                            Map<Long, List<Submission>> subsByTask,
                                                            Map<Long, EvaluationResult> resultMap,
                                                            ToIntFunction<Task> expectedResolver) {
        return tasks.stream().map(t -> {
            List<Submission> taskSubs = subsByTask.getOrDefault(t.getId(), List.of());
            List<BigDecimal> taskScores = taskSubs.stream()
                    .map(s -> resultMap.get(s.getId()))
                    .filter(r -> r != null && SCORED_STATUS.contains(r.getStatus())
                            && r.getTotalScore() != null)
                    .map(EvaluationResult::getTotalScore)
                    .toList();
            BigDecimal avg = taskScores.isEmpty() ? BigDecimal.ZERO
                    : taskScores.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                            .divide(BigDecimal.valueOf(taskScores.size()), 1, RoundingMode.HALF_UP);
            long submittedStudents = taskSubs.stream().map(Submission::getStudentId)
                    .filter(Objects::nonNull).distinct().count();
            int expected = expectedResolver.applyAsInt(t);
            BigDecimal rate = expected <= 0 ? BigDecimal.ZERO
                    : BigDecimal.valueOf(submittedStudents)
                            .multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(expected), 1, RoundingMode.HALF_UP)
                            .min(BigDecimal.valueOf(100));
            return new ReportOverviewDTO.TaskStat(t.getId(), t.getTitle(),
                    taskSubs.size(), taskScores.size(), avg, rate);
        }).toList();
    }

    /** 图2 均分分布（0-59/60-69/70-79/80-89/90-100）。 */
    private List<ReportOverviewDTO.RangeCount> buildScoreDist(List<BigDecimal> scores) {
        return List.of(
                new ReportOverviewDTO.RangeCount("0-59",
                        scores.stream().filter(s -> s.compareTo(bd(60)) < 0).count()),
                new ReportOverviewDTO.RangeCount("60-69",
                        scores.stream()
                                .filter(s -> s.compareTo(bd(60)) >= 0 && s.compareTo(bd(70)) < 0)
                                .count()),
                new ReportOverviewDTO.RangeCount("70-79",
                        scores.stream()
                                .filter(s -> s.compareTo(bd(70)) >= 0 && s.compareTo(bd(80)) < 0)
                                .count()),
                new ReportOverviewDTO.RangeCount("80-89",
                        scores.stream()
                                .filter(s -> s.compareTo(bd(80)) >= 0 && s.compareTo(bd(90)) < 0)
                                .count()),
                new ReportOverviewDTO.RangeCount("90-100",
                        scores.stream().filter(s -> s.compareTo(bd(90)) >= 0).count()));
    }

    /** 图3 指标雷达（metric_scores JSON 逐键均分；解析失败行跳过并留痕——聚合容错不阻塞报表）。 */
    private List<ReportOverviewDTO.RadarPoint> buildRadar(Map<Long, EvaluationResult> resultMap) {
        Map<String, List<BigDecimal>> metricAgg = new LinkedHashMap<>();
        for (EvaluationResult r : resultMap.values()) {
            if (!SCORED_STATUS.contains(r.getStatus()) || r.getMetricScores() == null) {
                continue;
            }
            try {
                Map<String, BigDecimal> ms = objectMapper.readValue(r.getMetricScores(),
                        new TypeReference<Map<String, BigDecimal>>() {
                        });
                ms.forEach((k, v) -> metricAgg.computeIfAbsent(k, x -> new ArrayList<>()).add(v));
            } catch (Exception e) {
                log.warn("metric_scores解析失败跳过该行: submissionId={} err={}",
                        r.getSubmissionId(), e.getMessage());
            }
        }
        return metricAgg.entrySet().stream()
                .map(e -> new ReportOverviewDTO.RadarPoint(e.getKey(),
                        e.getValue().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                                .divide(BigDecimal.valueOf(e.getValue().size()), 1, RoundingMode.HALF_UP)))
                .toList();
    }

    /** 分差段：≤5 / 6-10 / 11-20 / >20 / 无复核对（教师未复核不计段）。 */
    private List<ReportOverviewDTO.RangeCount> buildGapDist(List<Long> subIds) {
        List<EvaluationHistory> histories = subIds.isEmpty() ? List.of()
                : evaluationHistoryMapper.selectList(
                        new LambdaQueryWrapper<EvaluationHistory>()
                                .in(EvaluationHistory::getSubmissionId, subIds));
        Map<Long, List<EvaluationHistory>> bySub = histories.stream()
                .collect(Collectors.groupingBy(EvaluationHistory::getSubmissionId));
        List<BigDecimal> gaps = new ArrayList<>();
        for (List<EvaluationHistory> group : bySub.values()) {
            var ai = group.stream().filter(h -> "AI_INITIAL".equals(h.getSource()))
                    .max(Comparator.comparing(EvaluationHistory::getVersionNo));
            var teacher = group.stream().filter(h ->
                            "TEACHER_REVIEW".equals(h.getSource()) || "RE_EVALUATE".equals(h.getSource()))
                    .max(Comparator.comparing(EvaluationHistory::getVersionNo));
            if (ai.isPresent() && teacher.isPresent()
                    && ai.get().getTotalScore() != null && teacher.get().getTotalScore() != null) {
                gaps.add(teacher.get().getTotalScore().subtract(ai.get().getTotalScore()).abs());
            }
        }
        return List.of(
                new ReportOverviewDTO.RangeCount("≤5", gaps.stream().filter(g -> g.compareTo(bd(5)) <= 0).count()),
                new ReportOverviewDTO.RangeCount("6-10",
                        gaps.stream()
                                .filter(g -> g.compareTo(bd(5)) > 0 && g.compareTo(bd(10)) <= 0)
                                .count()),
                new ReportOverviewDTO.RangeCount("11-20",
                        gaps.stream()
                                .filter(g -> g.compareTo(bd(10)) > 0 && g.compareTo(bd(20)) <= 0)
                                .count()),
                new ReportOverviewDTO.RangeCount(">20", gaps.stream().filter(g -> g.compareTo(bd(20)) > 0).count()),
                new ReportOverviewDTO.RangeCount("无复核", Math.max(subIds.size() - gaps.size(), 0)));
    }

    private static BigDecimal bd(int v) {
        return BigDecimal.valueOf(v);
    }

    private static List<Long> taskIds(List<Task> tasks) {
        return tasks.stream().map(Task::getId).toList();
    }
}
