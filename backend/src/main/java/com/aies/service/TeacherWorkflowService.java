package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.dto.EvaluationVO;
import com.aies.dto.TeacherWorkflowVO;
import com.aies.entity.EvaluationAppeal;
import com.aies.entity.EvaluationResult;
import com.aies.entity.Submission;
import com.aies.entity.SysClass;
import com.aies.entity.Task;
import com.aies.entity.User;
import com.aies.mapper.EvaluationAppealMapper;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SysClassMapper;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.UserMapper;
import com.aies.security.LoginPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 教师评价工作流：提交队列（班级/学生/状态筛选）、手动 AI 初评、待复核、归档历史。
 */
@Service
@RequiredArgsConstructor
public class TeacherWorkflowService {


    private final TaskMapper taskMapper;
    private final SubmissionMapper submissionMapper;
    private final EvaluationResultMapper evaluationResultMapper;
    private final EvaluationAppealMapper appealMapper;
    private final UserMapper userMapper;
    private final SysClassMapper classMapper;
    private final EvaluationCommandService evaluationCommandService;

    public Page<TeacherWorkflowVO> list(long page, long size, Long classId, String keyword,
                                        String stage, LoginPrincipal principal) {
        if (!RoleCodes.TEACHER.equals(principal.role())) {
            return new Page<>(page, size, 0);
        }
        List<Task> ownTasks = taskMapper.selectList(new LambdaQueryWrapper<Task>()
                .eq(Task::getTeacherId, principal.userId()));
        Map<Long, Task> taskMap = new HashMap<>();
        ownTasks.forEach(task -> taskMap.put(task.getId(), task));

        Map<Long, EvaluationAppeal> appealsByEvaluation = loadAssignedAppeals(principal.userId());
        List<Submission> submissions = loadSubmissions(ownTasks, appealsByEvaluation);
        if (submissions.isEmpty()) {
            return new Page<>(page, size, 0);
        }
        loadMissingTasks(submissions, taskMap);
        Map<Long, SysClass> classes = loadClasses(taskMap);
        Map<Long, EvaluationResult> evaluations = loadEvaluations(submissions);
        mergeEvaluationsAppeals(evaluations, appealsByEvaluation);
        Map<Long, User> users = loadUsers(submissions, evaluations, appealsByEvaluation);
        RowContext ctx = new RowContext(taskMap, evaluations, appealsByEvaluation, classes, users);
        List<TeacherWorkflowVO> rows = filterRows(submissions, ctx,
                new RowFilter(classId, keyword, stage));
        return paginate(rows, page, size);
    }

    /**
     * 行装配依赖的批量查询结果。
     *
     * @param taskMap 任务表
     * @param evaluations 提交对应的评价当前值
     * @param appeals 评价对应的申诉
     * @param classes 班级表
     * @param users 用户表
     */
    private record RowContext(Map<Long, Task> taskMap, Map<Long, EvaluationResult> evaluations,
                              Map<Long, EvaluationAppeal> appeals, Map<Long, SysClass> classes,
                              Map<Long, User> users) {
    }

    /**
     * 列表过滤条件。
     *
     * @param classId 班级 ID，null 表示不限
     * @param keyword 关键字，空表示不限
     * @param stage 阶段，空表示不限
     */
    private record RowFilter(Long classId, String keyword, String stage) {
    }

    /** 申诉改派：即使不是自己任务，也进入当前教师的待复核/历史。 */
    private Map<Long, EvaluationAppeal> loadAssignedAppeals(long teacherId) {
        List<EvaluationAppeal> assignedAppeals = appealMapper.selectList(
                new LambdaQueryWrapper<EvaluationAppeal>()
                        .eq(EvaluationAppeal::getAssignedTeacherId, teacherId)
                        .orderByDesc(EvaluationAppeal::getId));
        Map<Long, EvaluationAppeal> appealsByEvaluation = new LinkedHashMap<>();
        for (EvaluationAppeal appeal : assignedAppeals) {
            appealsByEvaluation.putIfAbsent(appeal.getEvaluationId(), appeal);
        }
        return appealsByEvaluation;
    }

    /** 本人任务下的提交 + 被改派申诉涉及的提交；剔除已取消与解析失败。 */
    private List<Submission> loadSubmissions(List<Task> ownTasks,
                                             Map<Long, EvaluationAppeal> appealsByEvaluation) {
        List<Submission> submissions = new ArrayList<>();
        if (!ownTasks.isEmpty()) {
            submissions.addAll(submissionMapper.selectList(new LambdaQueryWrapper<Submission>()
                    .in(Submission::getTaskId, ownTasks.stream().map(Task::getId).toList())));
        }
        for (EvaluationAppeal appeal : appealsByEvaluation.values()) {
            if (submissions.stream().noneMatch(s -> Objects.equals(s.getId(), appeal.getSubmissionId()))) {
                Submission s = submissionMapper.selectById(appeal.getSubmissionId());
                if (s != null) {
                    submissions.add(s);
                }
            }
        }
        // 已取消与解析失败的提交不进入教师工作流（失败文件对学生已提示并取消）
        submissions.removeIf(s -> Integer.valueOf(1).equals(s.getCanceled())
                || "FAILED".equals(s.getParseStatus()));
        return submissions;
    }

    /** 补齐申诉带来但不在本人任务列表里的任务。 */
    private void loadMissingTasks(List<Submission> submissions, Map<Long, Task> taskMap) {
        Set<Long> allTaskIds = submissions.stream().map(Submission::getTaskId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (!allTaskIds.isEmpty()) {
            taskMapper.selectBatchIds(allTaskIds)
                    .forEach(task -> taskMap.putIfAbsent(task.getId(), task));
        }
    }

    private Map<Long, SysClass> loadClasses(Map<Long, Task> taskMap) {
        Set<Long> classIds = taskMap.values().stream().map(Task::getClassId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        return classIds.isEmpty() ? Map.of()
                : classMapper.selectBatchIds(classIds).stream()
                .collect(Collectors.toMap(SysClass::getId, c -> c, (a, b) -> a));
    }

    private Map<Long, EvaluationResult> loadEvaluations(List<Submission> submissions) {
        List<Long> submissionIds = submissions.stream().map(Submission::getId).toList();
        return evaluationResultMapper.selectList(
                        new LambdaQueryWrapper<EvaluationResult>()
                                .in(EvaluationResult::getSubmissionId, submissionIds))
                .stream()
                .collect(Collectors.toMap(EvaluationResult::getSubmissionId, e -> e, (a, b) -> a));
    }

    /** 合并评价上的申诉（PENDING 优先覆盖已 RESOLVED 的旧记录）。 */
    private void mergeEvaluationsAppeals(Map<Long, EvaluationResult> evaluations,
                                         Map<Long, EvaluationAppeal> appealsByEvaluation) {
        Set<Long> evaluationIds = evaluations.values().stream().map(EvaluationResult::getId)
                .collect(Collectors.toSet());
        if (evaluationIds.isEmpty()) {
            return;
        }
        appealMapper.selectList(new LambdaQueryWrapper<EvaluationAppeal>()
                        .in(EvaluationAppeal::getEvaluationId, evaluationIds))
                .forEach(appeal -> {
                    EvaluationAppeal existing = appealsByEvaluation.get(appeal.getEvaluationId());
                    if (existing == null
                            || ("RESOLVED".equals(existing.getStatus())
                            && "PENDING".equals(appeal.getStatus()))) {
                        appealsByEvaluation.put(appeal.getEvaluationId(), appeal);
                    }
                });
    }

    private Map<Long, User> loadUsers(List<Submission> submissions,
                                      Map<Long, EvaluationResult> evaluations,
                                      Map<Long, EvaluationAppeal> appealsByEvaluation) {
        Set<Long> userIds = new java.util.HashSet<>();
        submissions.forEach(s -> userIds.add(s.getStudentId()));
        evaluations.values().forEach(e -> {
            if (e.getReviewerId() != null) {
                userIds.add(e.getReviewerId());
            }
        });
        appealsByEvaluation.values().forEach(a -> {
            if (a.getAssignedTeacherId() != null) {
                userIds.add(a.getAssignedTeacherId());
            }
        });
        return userIds.isEmpty() ? Map.of()
                : userMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));
    }

    /** 逐条装配并按班级/关键字/阶段过滤，最后按提交时间倒序。 */
    private List<TeacherWorkflowVO> filterRows(List<Submission> submissions, RowContext ctx,
                                               RowFilter filter) {
        List<TeacherWorkflowVO> rows = new ArrayList<>();
        for (Submission submission : submissions) {
            Task task = ctx.taskMap().get(submission.getTaskId());
            EvaluationResult evaluation = ctx.evaluations().get(submission.getId());
            EvaluationAppeal appeal = evaluation == null ? null
                    : ctx.appeals().get(evaluation.getId());
            TeacherWorkflowVO vo = buildRow(submission, task, evaluation, appeal,
                    ctx.classes(), ctx.users());
            if (filter.classId() != null && !Objects.equals(vo.getClassId(), filter.classId())) {
                continue;
            }
            if (!matchesKeyword(vo, filter.keyword())) {
                continue;
            }
            if (!matchesStage(vo, filter.stage())) {
                continue;
            }
            rows.add(vo);
        }
        rows.sort(Comparator.comparing(TeacherWorkflowVO::getSubmitTime,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return rows;
    }

    private Page<TeacherWorkflowVO> paginate(List<TeacherWorkflowVO> rows, long page, long size) {
        long total = rows.size();
        long from = Math.max(0, (page - 1) * size);
        int start = (int) Math.min(from, total);
        int end = (int) Math.min(start + size, total);
        Page<TeacherWorkflowVO> result = new Page<>(page, size, total);
        result.setRecords(rows.subList(start, end));
        return result;
    }

    public void triggerAi(long submissionId, LoginPrincipal principal) {
        evaluationCommandService.triggerAiEvaluation(submissionId, principal);
    }

    public EvaluationVO approve(long evaluationId, LoginPrincipal principal) {
        return evaluationCommandService.approveAi(evaluationId, principal);
    }

    private TeacherWorkflowVO buildRow(Submission submission, Task task,
                                       EvaluationResult evaluation, EvaluationAppeal appeal,
                                       Map<Long, SysClass> classes, Map<Long, User> users) {
        TeacherWorkflowVO vo = new TeacherWorkflowVO();
        vo.setSubmissionId(submission.getId());
        vo.setTaskId(submission.getTaskId());
        vo.setTaskTitle(task == null ? null : task.getTitle());
        vo.setClassId(task == null ? null : task.getClassId());
        SysClass clazz = task == null ? null : classes.get(task.getClassId());
        vo.setClassName(clazz == null ? null : clazz.getClassName());
        vo.setStudentId(submission.getStudentId());
        User student = users.get(submission.getStudentId());
        vo.setStudentName(student == null ? null
                : (student.getRealName() == null || student.getRealName().isBlank()
                        ? student.getUsername() : student.getRealName()));
        vo.setStudentUsername(student == null ? null : student.getUsername());
        vo.setFileName(submission.getFileName());
        vo.setVersionNo(submission.getVersionNo());
        vo.setParseStatus(submission.getParseStatus());
        vo.setSubmitTime(submission.getCreateTime());
        if (evaluation != null) {
            vo.setEvaluationId(evaluation.getId());
            vo.setEvaluationStatus(evaluation.getStatus());
            vo.setTotalScore(evaluation.getTotalScore());
            vo.setCurrentVersionNo(evaluation.getCurrentVersionNo());
            vo.setAiModel(evaluation.getAiModel());
            vo.setEvaluationUpdateTime(evaluation.getUpdateTime());
            vo.setLastEvaluator(lastEvaluator(evaluation, users));
            vo.setCanTriggerAi(EvaluationService.STATUS_FAILED.equals(evaluation.getStatus()));
        } else {
            vo.setCanTriggerAi("SUCCESS".equals(submission.getParseStatus()));
        }
        if (appeal != null) {
            vo.setAppealId(appeal.getId());
            vo.setAppealStatus(appeal.getStatus());
            vo.setAssignedTeacherId(appeal.getAssignedTeacherId());
            vo.setAppealReason(appeal.getReason());
            User assigned = users.get(appeal.getAssignedTeacherId());
            vo.setAssignedTeacherName(assigned == null ? null
                    : (assigned.getRealName() == null || assigned.getRealName().isBlank()
                            ? assigned.getUsername() : assigned.getRealName()));
        }
        return vo;
    }

    private String lastEvaluator(EvaluationResult evaluation, Map<Long, User> users) {
        if (EvaluationService.STATUS_REVIEWED.equals(evaluation.getStatus())
                && evaluation.getReviewerId() != null) {
            User reviewer = users.get(evaluation.getReviewerId());
            String name = reviewer == null ? null
                    : (reviewer.getRealName() == null || reviewer.getRealName().isBlank()
                            ? reviewer.getUsername() : reviewer.getRealName());
            return "教师 · " + (name == null ? "未知教师" : name);
        }
        if (evaluation.getAiModel() != null && !evaluation.getAiModel().isBlank()) {
            return "AI · " + evaluation.getAiModel();
        }
        if (EvaluationService.STATUS_AI_DONE.equals(evaluation.getStatus())) {
            return "AI";
        }
        if (EvaluationService.STATUS_PENDING.equals(evaluation.getStatus())) {
            return "AI · 处理中";
        }
        if (EvaluationService.STATUS_FAILED.equals(evaluation.getStatus())) {
            return "AI · 失败";
        }
        return "—";
    }

    private boolean matchesKeyword(TeacherWorkflowVO vo, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return true;
        }
        String kw = keyword.trim().toLowerCase(Locale.ROOT);
        return contains(vo.getTaskTitle(), kw) || contains(vo.getStudentName(), kw)
                || contains(vo.getStudentUsername(), kw) || contains(vo.getFileName(), kw);
    }

    private boolean contains(String value, String keyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(keyword);
    }

    private boolean matchesStage(TeacherWorkflowVO vo, String stage) {
        if (stage == null || stage.isBlank() || "all".equals(stage)) {
            return true;
        }
        String status = vo.getEvaluationStatus();
        boolean aiPending = status == null || EvaluationService.STATUS_PENDING.equals(status)
                || EvaluationService.STATUS_FAILED.equals(status);
        boolean appealPending = "PENDING".equals(vo.getAppealStatus());
        return switch (stage) {
            case "ai" -> aiPending;
            case "review" -> EvaluationService.STATUS_AI_DONE.equals(status) || appealPending;
            case "history" -> EvaluationService.STATUS_REVIEWED.equals(status) && !appealPending;
            default -> true;
        };
    }
}
