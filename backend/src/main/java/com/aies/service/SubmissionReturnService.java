package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.common.RecommendCacheEvictEvent;
import com.aies.common.ReportCacheEvictEvent;
import com.aies.common.RoleCodes;
import com.aies.dto.SubmissionReturnVO;
import com.aies.entity.Submission;
import com.aies.entity.Task;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.TaskMapper;
import com.aies.security.LoginPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 学生申请打回、发布教师批准或拒绝，以及原提交的受控清理。 */
@Service
@RequiredArgsConstructor
public class SubmissionReturnService {
    private static final List<String> WORKER_PREFIXES = List.of("parse:", "eval:");
    private static final String PENDING = "PENDING";
    private static final String SELECT = """
            SELECT r.*,t.title AS task_title,u.real_name AS student_name
            FROM submission_return_request r
            JOIN task t ON t.id=r.task_id JOIN sys_user u ON u.id=r.student_id
            """;

    private final JdbcTemplate jdbc;
    private final TaskMapper tasks;
    private final SubmissionMapper submissions;
    private final SubmissionFileCleanupService cleanup;
    private final MqProcessingGuard guard;
    private final NotificationService notifications;
    private final ApplicationEventPublisher events;

    public List<SubmissionReturnVO> list(LoginPrincipal principal) {
        String scope = switch (principal.role()) {
            case RoleCodes.STUDENT -> "r.student_id";
            case RoleCodes.TEACHER -> "t.teacher_id";
            default -> throw new BusinessException(ErrorCode.FORBIDDEN);
        };
        return jdbc.query(SELECT + " WHERE " + scope + "=? ORDER BY r.id DESC",
                new BeanPropertyRowMapper<>(SubmissionReturnVO.class), principal.userId());
    }

    @Transactional(rollbackFor = Exception.class)
    @OperationLog(value = "RETURN_REQUEST", module = "submission", target = "submission")
    public void request(long submissionId, String reason, LoginPrincipal principal) {
        if (!RoleCodes.STUDENT.equals(principal.role())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        Submission submission = submissions.selectById(submissionId);
        if (submission == null || !Objects.equals(submission.getStudentId(), principal.userId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        Task task = tasks.lockForSubmission(submission.getTaskId());
        OperationAuditConfig.link("taskId", submission.getTaskId());
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        List<Submission> rows = submissions.lockStudentTask(task.getId(), principal.userId());
        requireLatest(rows, submissionId);
        List<Long> pending = jdbc.queryForList("SELECT id FROM submission_return_request"
                + " WHERE task_id=? AND student_id=? AND status='PENDING' FOR UPDATE",
                Long.class, task.getId(), principal.userId());
        if (!pending.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "已有待处理的打回申请");
        }
        jdbc.update("INSERT INTO submission_return_request(task_id,student_id,submission_id,reason)"
                + " VALUES (?,?,?,?)", task.getId(), principal.userId(), submissionId, reason.trim());
        notifications.notify(task.getTeacherId(), "SUBMISSION", "新的作业打回申请",
                "任务「" + task.getTitle() + "」有学生申请打回，请处理。", "/modules?group=teaching&child=returns");
    }

    @Transactional(rollbackFor = Exception.class)
    @OperationLog(value = "RETURN_DECIDE", module = "submission", target = "returnRequest")
    public void decide(long requestId, boolean approve, String reason, LoginPrincipal principal) {
        if (!RoleCodes.TEACHER.equals(principal.role())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        SubmissionReturnVO initial = find(requestId, false);
        Task task = tasks.lockForSubmission(initial.getTaskId());
        if (task == null || !Objects.equals(task.getTeacherId(), principal.userId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        SubmissionReturnVO request = find(requestId, true);
        OperationAuditConfig.link("taskId", request.getTaskId());
        OperationAuditConfig.link("submissionId", request.getSubmissionId());
        if (!PENDING.equals(request.getStatus())) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "该申请已经处理");
        }
        if (approve) {
            approve(task, request);
        } else {
            jdbc.update("UPDATE submission_return_request SET status='REJECTED',decision_reason=?,"
                    + "decision_time=NOW() WHERE id=?", reason.trim(), requestId);
            notifications.notify(request.getStudentId(), "SUBMISSION", "打回申请未通过",
                    reason.trim(), "/modules?group=study&child=submissions");
        }
    }

    private void approve(Task task, SubmissionReturnVO request) {
        List<Submission> rows = submissions.lockStudentTask(task.getId(), request.getStudentId());
        requireLatest(rows, request.getSubmissionId());
        lockWorkers(rows);
        for (Submission row : rows) {
            removeSubmission(row);
        }
        jdbc.update("UPDATE submission_return_request SET status='APPROVED',decision_time=NOW() WHERE id=?",
                request.getId());
        events.publishEvent(new RecommendCacheEvictEvent(request.getStudentId()));
        events.publishEvent(new ReportCacheEvictEvent(task.getId(), request.getStudentId()));
        notifications.notify(request.getStudentId(), "SUBMISSION", "作业已打回",
                "任务「" + task.getTitle() + "」获准重新提交一次，旧提交将清理。",
                "/tasks/" + task.getId() + "/submit");
    }

    private SubmissionReturnVO find(long id, boolean lock) {
        List<SubmissionReturnVO> rows = jdbc.query(SELECT + " WHERE r.id=?" + (lock ? " FOR UPDATE" : ""),
                new BeanPropertyRowMapper<>(SubmissionReturnVO.class), id);
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return rows.get(0);
    }

    private void requireLatest(List<Submission> rows, long id) {
        Submission latest = rows.stream().filter(s -> !Integer.valueOf(1).equals(s.getCanceled()))
                .findFirst().orElse(null);
        if (latest == null || !Objects.equals(latest.getId(), id)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
    }

    private void lockWorkers(List<Submission> rows) {
        Map<String, String> locks = new LinkedHashMap<>();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                locks.forEach(guard::unlock);
            }
        });
        for (Submission row : rows) {
            for (String type : WORKER_PREFIXES) {
                String key = type + row.getId();
                String token = guard.tryLockStrict(key, Duration.ofMinutes(5));
                if (token == null) {
                    throw new BusinessException(ErrorCode.PARAM_ERROR, "作业正在解析或评分，请稍后再处理打回申请");
                }
                locks.put(key, token);
            }
        }
    }

    private void removeSubmission(Submission row) {
        cleanup.enqueue(row.getFileKey(), false);
        cleanup.enqueue(row.getParsedTextKey(), false);
        List<String> traces = jdbc.queryForList("SELECT trace_id FROM evaluation_result WHERE submission_id=?"
                + " UNION SELECT trace_id FROM evaluation_history WHERE submission_id=?",
                String.class, row.getId(), row.getId());
        for (String trace : traces) {
            if (trace != null && trace.matches("[0-9a-fA-F]{32}")) {
                cleanup.enqueue("trace/" + trace + ".json", true);
                jdbc.update("DELETE FROM trace_compensation WHERE trace_id=?", trace);
            }
        }
        jdbc.update("DELETE FROM evaluation_appeal WHERE submission_id=?"
                + " OR evaluation_id IN (SELECT id FROM evaluation_result WHERE submission_id=?)",
                row.getId(), row.getId());
        jdbc.update("DELETE FROM evaluation_history WHERE submission_id=?"
                + " OR evaluation_id IN (SELECT id FROM evaluation_result WHERE submission_id=?)",
                row.getId(), row.getId());
        jdbc.update("DELETE FROM evaluation_result WHERE submission_id=?", row.getId());
        if (submissions.deleteById(row.getId()) != 1) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "提交记录已变更，请重新处理");
        }
    }
}
