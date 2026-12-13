package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.dto.admin.AdminDtos.AdminEvaluationVO;
import com.aies.common.RoleCodes;
import com.aies.entity.EvaluationResult;
import com.aies.common.RoleCodes;
import com.aies.entity.Submission;
import com.aies.common.RoleCodes;
import com.aies.entity.Task;
import com.aies.common.RoleCodes;
import com.aies.entity.User;
import com.aies.common.RoleCodes;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.common.RoleCodes;
import com.aies.mapper.SubmissionMapper;
import com.aies.common.RoleCodes;
import com.aies.mapper.TaskMapper;
import com.aies.common.RoleCodes;
import com.aies.mapper.UserMapper;
import com.aies.common.RoleCodes;
import com.aies.security.LoginPrincipal;
import com.aies.common.RoleCodes;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.aies.common.RoleCodes;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.aies.common.RoleCodes;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.aies.common.RoleCodes;
import lombok.RequiredArgsConstructor;
import com.aies.common.RoleCodes;
import org.springframework.stereotype.Service;
import com.aies.common.RoleCodes;
import org.springframework.util.StringUtils;

import com.aies.common.RoleCodes;
import java.util.List;
import com.aies.common.RoleCodes;
import java.util.Map;
import com.aies.common.RoleCodes;
import java.util.Objects;
import com.aies.common.RoleCodes;
import java.util.function.Function;
import com.aies.common.RoleCodes;
import java.util.stream.Collectors;

/**
 * 管理端评价列表（管理员查看教师评价/复核历史入口，M3）。
 *
 * <p>只读聚合 evaluation_result + submission + task + sys_user；详情与版本链复用现有
 * E-01/E-04/E-05 端点（管理员具备 evaluation:view / evaluation:history:view）。</p>
 */
@Service
@RequiredArgsConstructor
public class AdminEvaluationService {


    private final EvaluationResultMapper evaluationResultMapper;
    private final SubmissionMapper submissionMapper;
    private final TaskMapper taskMapper;
    private final UserMapper userMapper;

    public Page<AdminEvaluationVO> list(long page, long size, String status) {
        return list(page, size, status, null);
    }

    /**
     * 评价列表按角色收口：管理员全局；教师仅本人任务下的提交；其他角色空页。
     * 教师复核页与管理员「评价与复核」共用本端点。
     */
    public Page<AdminEvaluationVO> list(long page, long size, String status, LoginPrincipal principal) {
        return list(page, size, status, null, null, principal);
    }

    /** 列表排序：sortBy 仅接受白名单字段，非法值退回默认（更新时间倒序）。 */
    public Page<AdminEvaluationVO> list(long page, long size, String status,
                                        String sortBy, String sortOrder, LoginPrincipal principal) {
        LambdaQueryWrapper<EvaluationResult> wrapper = new LambdaQueryWrapper<>();
        if (principal != null && !RoleCodes.ADMIN.equals(principal.role())) {
            if (!RoleCodes.TEACHER.equals(principal.role())) {
                return emptyPage(page, size);
            }
            List<Long> ownTaskIds = taskMapper.selectList(new QueryWrapper<Task>()
                            .select("id")
                            .eq("teacher_id", principal.userId()))
                    .stream().map(Task::getId).toList();
            if (ownTaskIds.isEmpty()) {
                return emptyPage(page, size);
            }
            List<Long> ownSubmissionIds = submissionMapper.selectList(
                            new QueryWrapper<Submission>()
                                    .select("id")
                                    .in("task_id", ownTaskIds))
                    .stream().map(Submission::getId).toList();
            if (ownSubmissionIds.isEmpty()) {
                return emptyPage(page, size);
            }
            wrapper.in(EvaluationResult::getSubmissionId, ownSubmissionIds);
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(EvaluationResult::getStatus, status.trim());
        }
        boolean asc = "asc".equalsIgnoreCase(sortOrder);
        switch (sortBy == null ? "" : sortBy) {
            case "totalScore" -> wrapper.orderBy(true, asc, EvaluationResult::getTotalScore);
            case "status" -> wrapper.orderBy(true, asc, EvaluationResult::getStatus);
            case "submissionId" -> wrapper.orderBy(true, asc, EvaluationResult::getSubmissionId);
            case "updateTime" -> wrapper.orderBy(true, asc, EvaluationResult::getUpdateTime);
            default -> wrapper.orderByDesc(EvaluationResult::getUpdateTime)
                    .orderByDesc(EvaluationResult::getId);
        }
        Page<EvaluationResult> result = evaluationResultMapper.selectPage(Page.of(page, size), wrapper);

        List<Long> submissionIds = result.getRecords().stream()
                .map(EvaluationResult::getSubmissionId).filter(Objects::nonNull).distinct().toList();
        Map<Long, Submission> submissions = submissionIds.isEmpty() ? Map.of()
                : submissionMapper.selectBatchIds(submissionIds).stream()
                        .collect(Collectors.toMap(Submission::getId, Function.identity(),
                                (left, right) -> left));
        List<Long> taskIds = submissions.values().stream()
                .map(Submission::getTaskId).filter(Objects::nonNull).distinct().toList();
        Map<Long, Task> tasks = taskIds.isEmpty() ? Map.of()
                : taskMapper.selectBatchIds(taskIds).stream()
                        .collect(Collectors.toMap(Task::getId, Function.identity(),
                                (left, right) -> left));
        List<Long> userIds = java.util.stream.Stream.concat(
                        submissions.values().stream().map(Submission::getStudentId),
                        tasks.values().stream().map(Task::getTeacherId))
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, User> users = userIds.isEmpty() ? Map.of()
                : userMapper.selectBatchIds(userIds).stream()
                        .collect(Collectors.toMap(User::getId, Function.identity(),
                                (left, right) -> left));

        List<AdminEvaluationVO> records = result.getRecords().stream()
                .map(evaluation -> {
                    Submission submission = submissions.get(evaluation.getSubmissionId());
                    Task task = submission == null ? null : tasks.get(submission.getTaskId());
                    User student = submission == null ? null : users.get(submission.getStudentId());
                    User teacher = task == null ? null : users.get(task.getTeacherId());
                    return new AdminEvaluationVO(evaluation.getId(), evaluation.getSubmissionId(),
                            task == null ? null : task.getId(), task == null ? null : task.getTitle(),
                            displayName(student), displayName(teacher), evaluation.getStatus(),
                            evaluation.getTotalScore(), evaluation.getCurrentVersionNo(),
                            evaluation.getUpdateTime());
                })
                .toList();
        Page<AdminEvaluationVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(records);
        return voPage;
    }

    private Page<AdminEvaluationVO> emptyPage(long page, long size) {
        return new Page<>(page, size, 0);
    }

    private String displayName(User user) {
        if (user == null) {
            return null;
        }
        return StringUtils.hasText(user.getRealName()) ? user.getRealName() : user.getUsername();
    }
}
