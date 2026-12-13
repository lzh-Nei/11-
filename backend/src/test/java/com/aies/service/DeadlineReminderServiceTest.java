package com.aies.service;

import com.aies.entity.Task;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 截止提醒单测：每任务一次批量取回已触达接收人（不按学生逐个查库），已提醒学生跳过。
 */
class DeadlineReminderServiceTest {

    private TaskMapper taskMapper;
    private UserMapper userMapper;
    private NotificationService notificationService;
    private DeadlineReminderService service;

    @BeforeEach
    void setUp() {
        taskMapper = mock(TaskMapper.class);
        userMapper = mock(UserMapper.class);
        notificationService = mock(NotificationService.class);
        service = new DeadlineReminderService(taskMapper, userMapper, notificationService);
    }

    @Test
    void remindSkipsNotifiedStudentsWithSingleBatchQuery() {
        when(taskMapper.selectList(any())).thenReturn(List.of(task(9L, 3L)));
        when(userMapper.selectStudentIdsByClassId(3L)).thenReturn(List.of(11L, 12L));
        when(notificationService.receiversOf("DEADLINE", "/tasks/9/submit"))
                .thenReturn(Set.of(11L));

        int created = service.remind(LocalDateTime.now(), 24);

        assertThat(created).isEqualTo(1);
        verify(notificationService, times(1)).receiversOf("DEADLINE", "/tasks/9/submit");
        verify(notificationService).notify(eq(12L), eq("DEADLINE"), anyString(), anyString(),
                eq("/tasks/9/submit"));
        verify(notificationService, never()).notify(eq(11L), anyString(), anyString(), anyString(),
                anyString());
    }

    @Test
    void remindIgnoresTaskWithoutClass() {
        Task orphan = task(10L, null);
        when(taskMapper.selectList(any())).thenReturn(List.of(orphan));

        int created = service.remind(LocalDateTime.now(), 24);

        assertThat(created).isZero();
        verify(notificationService, never()).notify(anyLong(), anyString(), anyString(),
                anyString(), anyString());
    }

    private Task task(long id, Long classId) {
        Task task = new Task();
        task.setId(id);
        task.setTitle("实验一");
        task.setClassId(classId);
        task.setStatus("PUBLISHED");
        task.setDeadline(LocalDateTime.now().plusHours(2));
        return task;
    }
}
