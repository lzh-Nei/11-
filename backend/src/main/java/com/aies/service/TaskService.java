package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.common.RecommendClassEvictEvent;
import com.aies.dto.TaskCreateRequest;
import com.aies.dto.TaskMetricVO;
import com.aies.dto.TaskOwnerVO;
import com.aies.dto.TaskVO;
import com.aies.entity.EvaluationResult;
import com.aies.entity.Submission;
import com.aies.entity.Task;
import com.aies.entity.TaskMetric;
import com.aies.entity.User;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.TaskMetricMapper;
import com.aies.mapper.UserMapper;
import com.aies.security.LoginPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 任务域业务（03-03 §五 T-01/T-04/T-05 / UC-10/13 / 04-04 S-05 IDOR清单）。
 *
 * <p>视角裁剪：学生=本班任务（状态标签可筛）；教师=本人（teacher_id=本人）；管理员=全局。
 * 详情/提交仍经 requireVisible 限制，任务不存在与无权访问统一返回 40400（防探测）。</p>
 */
@Service
@RequiredArgsConstructor
public class TaskService {
    private static final String ARCHIVED_STAGE = "archived";
    private static final String SUBMITTED_STATE = "SUBMITTED";
    private static final String PENDING_STATE = "PENDING";

    private static final String STATUS_DRAFT = "DRAFT";
    private static final String STATUS_PUBLISHED = "PUBLISHED";
    private static final String STATUS_CLOSED = "CLOSED";
    /** UC-10：指标权重和必须等于100（双端校验的服务端手段，03-02 §3.3勘误） */
    private static final BigDecimal WEIGHT_SUM_REQUIRED = new BigDecimal("100");

    private final TaskMapper taskMapper;
    private final TaskMetricMapper taskMetricMapper;
    private final UserMapper userMapper;
    private final SubmissionMapper submissionMapper;
    private final EvaluationResultMapper evaluationResultMapper;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * T-01 创建任务（UC-10）：deadline→30006 / 班级归属→40301 / Σ≠100→40001，
     * 通过后 DRAFT 落库 + 指标集同事务写入。
     */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(value = "TASK_CREATE", module = "task", target = "task")
    public TaskVO create(TaskCreateRequest request, LoginPrincipal principal) {
        // UC-10 E2：截止时间早于当前→30006（Bean Validation只能给30000，故在应用层判）
        if (request.getDeadline().isBefore(LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.DEADLINE_INVALID);
        }
        // S-05 归属校验：目标班级必须存在且为本教师绑定班级（UC-10前置：教师已绑定班级）
        Long classTeacher = taskMapper.selectClassTeacher(request.getClassId());
        if (classTeacher == null) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(), "目标班级不存在");
        }
        if (classTeacher != principal.userId()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        // UC-10 E1：Σ=100（BigDecimal比较，兼容33.33×3与100.0的标度差）
        BigDecimal sum = request.getMetrics().stream()
                .map(TaskCreateRequest.MetricItem::getWeight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(WEIGHT_SUM_REQUIRED) != 0) {
            throw new BusinessException(ErrorCode.METRIC_WEIGHT_SUM_INVALID);
        }
        // 指标名重复前置校验（trim后不分大小写，与 uk_task_metric 的ci排序规则一致）
        TreeSet<String> distinctNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        request.getMetrics().forEach(item -> distinctNames.add(item.getMetricName().trim()));
        if (distinctNames.size() != request.getMetrics().size()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(), "指标名重复");
        }

        Task task = new Task();
        task.setTitle(request.getTitle().trim());
        task.setDescription(request.getDescription());
        task.setTeacherId(principal.userId());
        task.setClassId(request.getClassId());
        task.setDeadline(request.getDeadline());
        task.setStatus(STATUS_DRAFT);
        taskMapper.insert(task);

        request.getMetrics().forEach(item -> {
            TaskMetric metric = new TaskMetric();
            metric.setTaskId(task.getId());
            metric.setMetricName(item.getMetricName().trim());
            metric.setWeight(item.getWeight());
            metric.setSortOrder(item.getSortOrder() == null ? 0 : item.getSortOrder());
            taskMetricMapper.insert(metric);
        });

        List<TaskMetric> metrics = taskMetricMapper.selectList(
                new LambdaQueryWrapper<TaskMetric>()
                        .eq(TaskMetric::getTaskId, task.getId())
                        .orderByAsc(TaskMetric::getSortOrder)
                        .orderByAsc(TaskMetric::getId));
        return toVO(task, metrics, true);
    }

    /** 编辑任务：草稿可全量修改；已发布任务在无提交时可改结构，有提交时仅可改标题/说明/截止时间 */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(value = "TASK_UPDATE", module = "task", target = "task")
    public TaskVO update(long taskId, TaskCreateRequest request, LoginPrincipal principal) {
        Task task = requireManageable(taskId, principal, "编辑");
        validateTaskFields(request, principal);

        long submissions = submissionMapper.selectCount(new LambdaQueryWrapper<Submission>()
                .eq(Submission::getTaskId, taskId));
        if (submissions > 0) {
            if (!Objects.equals(task.getClassId(), request.getClassId())) {
                throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                        "任务已有学生提交，不能更换班级");
            }
            List<TaskMetric> existing = taskMetricMapper.selectList(
                    new LambdaQueryWrapper<TaskMetric>()
                            .eq(TaskMetric::getTaskId, taskId)
                            .orderByAsc(TaskMetric::getSortOrder)
                            .orderByAsc(TaskMetric::getId));
            if (!sameMetrics(existing, request.getMetrics())) {
                throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                        "任务已有学生提交，不能修改评分指标");
            }
        }

        task.setTitle(request.getTitle().trim());
        task.setDescription(request.getDescription());
        task.setClassId(request.getClassId());
        task.setDeadline(request.getDeadline());
        taskMapper.updateById(task);

        taskMetricMapper.delete(new LambdaQueryWrapper<TaskMetric>()
                .eq(TaskMetric::getTaskId, taskId));
        request.getMetrics().forEach(item -> {
            TaskMetric metric = new TaskMetric();
            metric.setTaskId(taskId);
            metric.setMetricName(item.getMetricName().trim());
            metric.setWeight(item.getWeight());
            metric.setSortOrder(item.getSortOrder() == null ? 0 : item.getSortOrder());
            taskMetricMapper.insert(metric);
        });

        List<TaskMetric> metrics = taskMetricMapper.selectList(
                new LambdaQueryWrapper<TaskMetric>()
                        .eq(TaskMetric::getTaskId, taskId)
                        .orderByAsc(TaskMetric::getSortOrder)
                        .orderByAsc(TaskMetric::getId));
        return toVO(task, metrics, true);
    }

    /** 发布教师归档自己的已截止任务，保留任务和所有关联记录。 */
    @OperationLog(value = "TASK_ARCHIVE", module = "task", target = "task")
    public void archive(long taskId, LoginPrincipal principal) {
        Task task = taskMapper.selectById(taskId);
        if (task == null || !RoleCodes.TEACHER.equals(principal.role())
                || task.getTeacherId() != principal.userId()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (task.getArchivedAt() != null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        int updated = taskMapper.update(null, new UpdateWrapper<Task>()
                .eq("id", taskId).eq("teacher_id", principal.userId()).isNull("archived_at")
                .and(w -> w.eq("status", STATUS_CLOSED).or(x -> x.eq("status", STATUS_PUBLISHED)
                        .le("deadline", now)))
                .set("status", STATUS_CLOSED).set("archived_at", now));
        if (updated == 0) {
            Task current = taskMapper.selectById(taskId);
            if (current == null || current.getArchivedAt() == null) {
                throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(), "仅能归档已截止任务");
            }
        }
    }

    /** 删除任务：草稿/已发布均可，但已有学生提交的任务禁止删除 */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(value = "TASK_DELETE", module = "task", target = "task")
    public void delete(long taskId, LoginPrincipal principal) {
        requireManageable(taskId, principal, "删除");
        long submissions = submissionMapper.selectCount(new LambdaQueryWrapper<Submission>()
                .eq(Submission::getTaskId, taskId));
        if (submissions > 0) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                    "任务已有学生提交，不能删除");
        }
        taskMetricMapper.delete(new LambdaQueryWrapper<TaskMetric>()
                .eq(TaskMetric::getTaskId, taskId));
        taskMapper.deleteById(taskId);
    }

    /** 可管理任务（草稿/已发布 + 归属）：教师=本人；管理员=全局；学生不可见；已关闭只读。 */
    private Task requireManageable(long taskId, LoginPrincipal principal, String action) {
        Task task = taskMapper.selectById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        switch (principal.role()) {
            case RoleCodes.TEACHER -> {
                if (task.getTeacherId() != principal.userId()) {
                    throw new BusinessException(ErrorCode.NOT_FOUND);
                }
            }
            case RoleCodes.STUDENT -> throw new BusinessException(ErrorCode.NOT_FOUND);
            default -> {
                // ADMIN：全局可管理（报表同口径）
            }
        }
        if (STATUS_CLOSED.equals(task.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                    "已关闭任务不能" + action + "，请保留用于评价追溯");
        }
        if (!STATUS_DRAFT.equals(task.getStatus()) && !STATUS_PUBLISHED.equals(task.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                    "任务状态不允许" + action);
        }
        return task;
    }

    /** 已有提交时：指标集合与顺序必须和原任务一致（名称不区分大小写，权重按数值比较）。 */
    private boolean sameMetrics(List<TaskMetric> existing,
                                List<TaskCreateRequest.MetricItem> requested) {
        if (existing.size() != requested.size()) {
            return false;
        }
        for (int i = 0; i < existing.size(); i++) {
            String existingName = existing.get(i).getMetricName();
            String requestedName = requested.get(i).getMetricName();
            if (existingName == null || requestedName == null
                    || !existingName.equalsIgnoreCase(requestedName.trim())) {
                return false;
            }
            if (existing.get(i).getWeight() == null || requested.get(i).getWeight() == null
                    || existing.get(i).getWeight().compareTo(requested.get(i).getWeight()) != 0) {
                return false;
            }
        }
        return true;
    }

    /** 创建/编辑共用字段校验：截止时间、班级归属、权重和、指标名唯一 */
    private void validateTaskFields(TaskCreateRequest request, LoginPrincipal principal) {
        if (request.getDeadline().isBefore(LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.DEADLINE_INVALID);
        }
        Long classTeacher = taskMapper.selectClassTeacher(request.getClassId());
        if (classTeacher == null) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(), "目标班级不存在");
        }
        if (classTeacher != principal.userId()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        BigDecimal sum = request.getMetrics().stream()
                .map(TaskCreateRequest.MetricItem::getWeight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(WEIGHT_SUM_REQUIRED) != 0) {
            throw new BusinessException(ErrorCode.METRIC_WEIGHT_SUM_INVALID);
        }
        TreeSet<String> distinctNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        request.getMetrics().forEach(item -> distinctNames.add(item.getMetricName().trim()));
        if (distinctNames.size() != request.getMetrics().size()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(), "指标名重复");
        }
    }

    /**
     * T-03 任务发布（UC-16前置）：DRAFT→PUBLISHED 状态机。
     * S-05 归属校验首行执行（教师=本人；管理员=全局；学生无 task:publish 权限点，
     * 此处仍作防御兜底），不存在与无权访问统一 40400 同形（防探测）。
     * 发布后指标集锁定（当前无指标编辑端点，锁定语义由"发布后不可再改"承载）。
     *
     * <p>截止自动关闭：由 {@code ScheduledMaintenanceService} 每分钟扫描
     * PUBLISHED 且 deadline 已过的任务并置 CLOSED（原 W6-C2 TODO 已落地）。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(value = "TASK_PUBLISH", module = "task", target = "task")
    public TaskVO publish(long taskId, LoginPrincipal principal) {
        Task task = taskMapper.selectById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        switch (principal.role()) {
            case RoleCodes.TEACHER -> {
                if (task.getTeacherId() != principal.userId()) {
                    throw new BusinessException(ErrorCode.NOT_FOUND);
                }
            }
            case RoleCodes.STUDENT -> throw new BusinessException(ErrorCode.NOT_FOUND);
            default -> {
                // ADMIN：全局可发布（报表同口径）
            }
        }
        // 状态机：仅 DRAFT 可发布；重复发布/已关闭→参数级状态冲突
        if (!STATUS_DRAFT.equals(task.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                    "仅草稿状态任务可发布，当前状态: " + task.getStatus());
        }
        task.setStatus(STATUS_PUBLISHED);
        task.setPublishTime(LocalDateTime.now());
        taskMapper.updateById(task);
        // 发布后该班学生待办立即多一条候选，按班失效其推荐缓存（AFTER_COMMIT 生效）
        eventPublisher.publishEvent(new RecommendClassEvictEvent(task.getClassId()));

        List<TaskMetric> metrics = taskMetricMapper.selectList(
                new LambdaQueryWrapper<TaskMetric>()
                        .eq(TaskMetric::getTaskId, taskId)
                        .orderByAsc(TaskMetric::getSortOrder)
                        .orderByAsc(TaskMetric::getId));
        return toVO(task, metrics, true);
    }

    /** 定时任务入口：关闭已过截止时间的已发布任务，返回更新条数 */
    @Transactional(rollbackFor = Exception.class)
    public int closeExpiredTasks(LocalDateTime now) {
        // 先取受影响班级再关闭：关闭后这些班的推荐缓存必须失效，否则最多残留一个 TTL
        List<Long> classIds = taskMapper.selectExpiredPublishedClassIds(now);
        int closed = taskMapper.closeExpiredPublished(now);
        if (closed > 0) {
            classIds.forEach(classId -> eventPublisher.publishEvent(new RecommendClassEvictEvent(classId)));
        }
        return closed;
    }

    /**
     * T-04 任务详情（UC-13）：S-05 归属校验首行执行（见04-04 §三清单），按角色装配提交统计。
     */
    public TaskVO getById(long taskId, LoginPrincipal principal) {
        Task task = requireVisible(taskId, principal);
        boolean teacherView = !RoleCodes.STUDENT.equals(principal.role());
        List<TaskMetric> metrics = taskMetricMapper.selectList(
                new LambdaQueryWrapper<TaskMetric>()
                        .eq(TaskMetric::getTaskId, taskId)
                        .orderByAsc(TaskMetric::getSortOrder)
                        .orderByAsc(TaskMetric::getId));
        TaskVO vo = toVO(task, metrics, teacherView);
        if (!teacherView) {
            fillMySubmissionStatus(List.of(vo), principal.userId());
        }
        fillOwnerNames(List.of(vo));
        return vo;
    }

    /** 批量补班级名/教师名；测试 mock 返回 null 时保持原值（前端有空值兜底）。 */
    private void fillOwnerNames(List<TaskVO> records) {
        if (records.isEmpty()) {
            return;
        }
        List<Long> taskIds = records.stream().map(TaskVO::getId).toList();
        List<TaskOwnerVO> owners = taskMapper.selectOwners(taskIds);
        if (owners == null) {
            return;
        }
        Map<Long, TaskOwnerVO> ownerMap = owners.stream()
                .collect(Collectors.toMap(TaskOwnerVO::getTaskId, owner -> owner,
                        (left, right) -> left));
        for (TaskVO vo : records) {
            TaskOwnerVO owner = ownerMap.get(vo.getId());
            if (owner != null) {
                vo.setClassName(owner.getClassName());
                vo.setTeacherName(owner.getTeacherName());
            }
        }
    }

    /**
     * 任务指标集查询（03-01 §2.3 SPI白名单承载：04-05 §四要求评价域经本方法取指标，
     * 禁直查task表Mapper——W7-C2 AI评分管道Prompt组装的数据源）。
     */
    public List<TaskMetric> listMetrics(long taskId) {
        List<TaskMetric> metrics = taskMetricMapper.selectList(
                new LambdaQueryWrapper<TaskMetric>()
                        .eq(TaskMetric::getTaskId, taskId)
                        .orderByAsc(TaskMetric::getSortOrder)
                        .orderByAsc(TaskMetric::getId));
        if (metrics.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                    "任务指标集为空，无法评分: taskId=" + taskId);
        }
        return metrics;
    }

    /**
     * T-05 任务列表：学生=本班+状态标签；教师=本人；管理员=全局。
     * 教师/管理员可用 stage（全部=非草稿 / 已发布=未过截止 / 已截止=关闭或已过截止）。
     */
    public Page<TaskVO> list(long page, long size, Long classId, String status,
                             LoginPrincipal principal) {
        return list(page, size, classId, status, null, null, principal);
    }

    public Page<TaskVO> list(long page, long size, Long classId, String status,
                             String stage, LoginPrincipal principal) {
        return list(page, size, classId, status, stage, null, principal);
    }

    public Page<TaskVO> list(long page, long size, Long classId, String status,
                             String stage, String submitState, LoginPrincipal principal) {
        return list(page, size, classId, status, stage, submitState, new Sort(null, null), principal);
    }

    /** 列表排序：sortBy/sortOrder 仅接受白名单字段，非法值退回默认（创建时间倒序）。 */
    public Page<TaskVO> list(long page, long size, Long classId, String status,
                             String stage, String submitState, Sort sort,
                             LoginPrincipal principal) {
        LambdaQueryWrapper<Task> wrapper = new LambdaQueryWrapper<>();
        if (ARCHIVED_STAGE.equals(stage) && !RoleCodes.STUDENT.equals(principal.role())) {
            wrapper.isNotNull(Task::getArchivedAt);
        } else if (RoleCodes.STUDENT.equals(principal.role())) {
            wrapper.and(w -> w.isNull(Task::getArchivedAt).or().inSql(Task::getId,
                    "SELECT task_id FROM submission_return_request WHERE student_id=" + principal.userId()
                            + " AND status='APPROVED' AND consumed_at IS NULL"));
        } else {
            wrapper.isNull(Task::getArchivedAt);
        }
        if (RoleCodes.STUDENT.equals(principal.role())) {
            applyStudentFilters(wrapper, principal, status, submitState);
        } else {
            if (RoleCodes.TEACHER.equals(principal.role())) {
                wrapper.eq(Task::getTeacherId, principal.userId());
            }
            if (classId != null) {
                wrapper.eq(Task::getClassId, classId);
            }
            if (StringUtils.hasText(stage)) {
                applyStage(wrapper, stage);
            } else if (StringUtils.hasText(status)) {
                wrapper.eq(Task::getStatus, status);
            }
        }
        boolean asc = "asc".equalsIgnoreCase(sort.order());
        switch (sort.field() == null ? "" : sort.field()) {
            case "title" -> wrapper.orderBy(true, asc, Task::getTitle);
            case "deadline" -> wrapper.orderBy(true, asc, Task::getDeadline);
            case "status" -> wrapper.orderBy(true, asc, Task::getStatus);
            case "createTime" -> wrapper.orderBy(true, asc, Task::getCreateTime);
            default -> wrapper.orderByDesc(Task::getCreateTime).orderByDesc(Task::getId);
        }
        Page<Task> result = taskMapper.selectPage(Page.of(page, size), wrapper);

        Map<Long, List<TaskMetric>> metricMap = groupMetricsByTask(result.getRecords());
        boolean teacherView = !RoleCodes.STUDENT.equals(principal.role());
        List<TaskVO> records = result.getRecords().stream()
                .map(task -> toVO(task, metricMap.getOrDefault(task.getId(), List.of()), teacherView))
                .toList();
        fillOwnerNames(records);
        if (RoleCodes.STUDENT.equals(principal.role())) {
            fillMySubmissionStatus(records, principal.userId());
        }
        Page<TaskVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(records);
        return voPage;
    }

    private void applyStage(LambdaQueryWrapper<Task> wrapper, String stage) {
        LocalDateTime now = LocalDateTime.now();
        switch (stage) {
            case "published" -> wrapper.eq(Task::getStatus, STATUS_PUBLISHED)
                    .gt(Task::getDeadline, now);
            case "ended" -> wrapper.and(w -> w.eq(Task::getStatus, STATUS_CLOSED)
                    .or(x -> x.eq(Task::getStatus, STATUS_PUBLISHED)
                            .lt(Task::getDeadline, now)));
            default -> wrapper.ne(Task::getStatus, STATUS_DRAFT);
        }
    }

    /** 任务详情按班级、发布状态和教师归属限制可见性。
     * public：submission 域（UC-16）复用同形规则，保证 40400 防探测口径单源。 */
    public Task requireVisible(long taskId, LoginPrincipal principal) {
        Task task = taskMapper.selectById(taskId);
        // 不存在与无权访问统一40400：学生探测他人任务/未发布任务不泄露存在性。
        // 已关闭任务对本班学生仍可见（列表本就展示 CLOSED），提交入口由 SubmissionService 的 40002 拦截
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        switch (principal.role()) {
            case RoleCodes.STUDENT -> {
                User user = userMapper.selectById(principal.userId());
                boolean sameClass = user != null && user.getClassId() != null
                        && user.getClassId().equals(task.getClassId());
                if (!sameClass || STATUS_DRAFT.equals(task.getStatus())) {
                    throw new BusinessException(ErrorCode.NOT_FOUND);
                }
            }
            case RoleCodes.TEACHER -> {
                if (task.getTeacherId() != principal.userId()) {
                    throw new BusinessException(ErrorCode.NOT_FOUND);
                }
            }
            default -> {
                // ADMIN：全局可见（报表同口径）
            }
        }
        return task;
    }

    private Map<Long, List<TaskMetric>> groupMetricsByTask(List<Task> tasks) {
        if (tasks.isEmpty()) {
            return Map.of();
        }
        List<Long> taskIds = tasks.stream().map(Task::getId).toList();
        return taskMetricMapper.selectList(new LambdaQueryWrapper<TaskMetric>()
                        .in(TaskMetric::getTaskId, taskIds)
                        .orderByAsc(TaskMetric::getSortOrder)
                        .orderByAsc(TaskMetric::getId))
                .stream()
                .collect(Collectors.groupingBy(TaskMetric::getTaskId));
    }

    /**
     * 学生视角补“我的提交状态/最新版本/评价锚点/得分”：
     * 每任务取本人未取消提交中版本号最大的一条，再批量联查评价记录。
     */
    private void fillMySubmissionStatus(List<TaskVO> records, long studentId) {
        if (records.isEmpty()) {
            return;
        }
        List<Long> taskIds = records.stream().map(TaskVO::getId).toList();
        List<Long> returnedTasks = taskMapper.availableReturnTasks(studentId, taskIds);
        records.forEach(vo -> vo.setMyResubmitAllowed(returnedTasks.contains(vo.getId())));
        List<Submission> submissions = submissionMapper.selectList(
                new LambdaQueryWrapper<Submission>()
                        .eq(Submission::getStudentId, studentId)
                        .in(Submission::getTaskId, taskIds)
                        .and(w -> w.eq(Submission::getCanceled, 0).or().isNull(Submission::getCanceled))
                        .orderByDesc(Submission::getVersionNo));
        if (submissions.isEmpty()) {
            return;
        }
        Map<Long, Submission> latestByTask = new HashMap<>(records.size());
        for (Submission submission : submissions) {
            latestByTask.putIfAbsent(submission.getTaskId(), submission);
        }
        List<Long> submissionIds = latestByTask.values().stream()
                .map(Submission::getId).toList();
        Map<Long, EvaluationResult> evalMap = new HashMap<>(submissionIds.size());
        evaluationResultMapper.selectList(new LambdaQueryWrapper<EvaluationResult>()
                        .in(EvaluationResult::getSubmissionId, submissionIds))
                .forEach(result -> evalMap.put(result.getSubmissionId(), result));
        for (TaskVO vo : records) {
            Submission submission = latestByTask.get(vo.getId());
            if (submission == null) {
                continue;
            }
            vo.setMySubmissionStatus("SUBMITTED");
            vo.setMyLatestVersion(submission.getVersionNo());
            EvaluationResult result = evalMap.get(submission.getId());
            if (result != null) {
                vo.setMyEvaluationId(result.getId());
                vo.setMyTotalScore(result.getTotalScore());
                if ("AI_DONE".equals(result.getStatus()) || "REVIEWED".equals(result.getStatus())) {
                    vo.setMySubmissionStatus("EVALUATED");
                }
            }
        }
    }

    private TaskVO toVO(Task task, List<TaskMetric> metrics, boolean withStats) {
        TaskVO vo = TaskVO.from(task,
                metrics.stream().map(TaskMetricVO::from).toList());
        if (withStats) {
            vo.setSubmissionCount(taskMapper.countSubmissions(task.getId()));
        }
        return vo;
    }

    private void applyStudentFilters(LambdaQueryWrapper<Task> wrapper, LoginPrincipal principal,
                                     String status, String submitState) {
        User user = userMapper.selectById(principal.userId());
        Long myClassId = (user == null) ? null : user.getClassId();
        wrapper.eq(Task::getClassId, myClassId == null ? -1L : myClassId);
        if (StringUtils.hasText(status)) {
            // 学生只允许查询已发布/已关闭；草稿状态不对外暴露
            if (STATUS_DRAFT.equals(status)) {
                wrapper.eq(Task::getId, -1L);
            } else {
                wrapper.eq(Task::getStatus, status);
            }
        } else {
            wrapper.ne(Task::getStatus, STATUS_DRAFT);
        }
        // “待提交/已提交”筛选：子查询限定本人未取消提交（id 为 long，无拼接风险）
        if (StringUtils.hasText(submitState)) {
            String submittedTaskSql = "SELECT task_id FROM submission WHERE student_id = "
                    + principal.userId() + " AND (canceled = 0 OR canceled IS NULL)";
            if (SUBMITTED_STATE.equalsIgnoreCase(submitState)) {
                wrapper.inSql(Task::getId, submittedTaskSql);
            } else if (PENDING_STATE.equalsIgnoreCase(submitState)) {
                wrapper.notInSql(Task::getId, submittedTaskSql);
            }
        }
    }

    /** 任务列表排序。
     * @param field 排序字段，由服务端白名单校验
     * @param order 排序方向，asc 表示升序
     */
    public record Sort(String field, String order) {
    }
}
