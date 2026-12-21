package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.common.ReportCacheEvictEvent;
import com.aies.dto.SubmissionReturnVO;
import com.aies.entity.Submission;
import com.aies.entity.Task;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.TaskMapper;
import com.aies.security.LoginPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 角色、任务归属及打回时全部旧提交的清理范围。 */
class SubmissionReturnServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final SubmissionMapper submissions = mock(SubmissionMapper.class);
    private final SubmissionFileCleanupService cleanup = mock(SubmissionFileCleanupService.class);
    private final MqProcessingGuard guard = mock(MqProcessingGuard.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final SubmissionReturnService service = new SubmissionReturnService(
            jdbc, tasks, submissions, cleanup, guard, notifications, events);
    private final LoginPrincipal student = new LoginPrincipal(3L, "jti", "raw", "STUDENT", Long.MAX_VALUE);
    private final LoginPrincipal teacher = new LoginPrincipal(2L, "jti", "raw", "TEACHER", Long.MAX_VALUE);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        Task task = new Task();
        task.setId(10L);
        task.setTeacherId(2L);
        task.setTitle("任务");
        when(tasks.lockForSubmission(10L)).thenReturn(task);
        SubmissionReturnVO request = new SubmissionReturnVO();
        request.setId(5L);
        request.setTaskId(10L);
        request.setStudentId(3L);
        request.setSubmissionId(21L);
        request.setStatus("PENDING");
        when(jdbc.query(anyString(), any(RowMapper.class), eq(5L))).thenReturn(List.of(request));
        when(guard.tryLockStrict(anyString(), any())).thenReturn("locked");
        when(submissions.deleteById(anyLong())).thenReturn(1);
    }

    @Test
    void onlyOwnerCanRequestReturn() {
        Submission other = row(21L, "other");
        other.setStudentId(9L);
        when(submissions.selectById(21L)).thenReturn(other);
        assertThatThrownBy(() -> service.request(21L, "提交错误", student))
                .isInstanceOf(BusinessException.class);
        verify(tasks, never()).lockForSubmission(anyLong());
    }

    @Test
    void onlyPublishingTeacherCanApprove() {
        LoginPrincipal another = new LoginPrincipal(7L, "jti", "raw", "TEACHER", Long.MAX_VALUE);
        assertThatThrownBy(() -> service.decide(5L, true, null, another))
                .isInstanceOf(BusinessException.class);
        verify(submissions, never()).deleteById(anyLong());
    }

    @Test
    void approvalQueuesAllOldVersionsAndRemovesRecords() {
        when(submissions.lockStudentTask(10L, 3L)).thenReturn(List.of(row(21L, "latest"), row(20L, "old")));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.decide(5L, true, null, teacher);
        } finally {
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(cleanup).enqueue("latest", false);
        verify(cleanup).enqueue("old", false);
        verify(submissions).deleteById(21L);
        verify(submissions).deleteById(20L);
        verify(events).publishEvent(any(ReportCacheEvictEvent.class));
        verify(guard).unlock("parse:21", "locked");
        verify(guard).unlock("eval:20", "locked");
    }

    private Submission row(long id, String key) {
        Submission row = new Submission();
        row.setId(id);
        row.setTaskId(10L);
        row.setStudentId(3L);
        row.setFileKey(key);
        row.setCanceled(0);
        return row;
    }
}
