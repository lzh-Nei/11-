package com.aies.service;

import com.aies.entity.Task;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.UserMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;

/**
 * 截止前站内提醒：对已发布且即将截止的任务，向班级学生各发一条通知。
 *
 * <p>幂等口径：同一接收人 + 类型 DEADLINE + 链接 /tasks/{id}/submit 只提醒一次
 * （每轮每任务一次批量取回已触达接收人，不按学生逐个查库）；
 * 通知属旁路能力，任何异常只记日志，不影响主业务。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeadlineReminderService {

    private static final String TYPE_DEADLINE = "DEADLINE";
    private static final String STATUS_PUBLISHED = "PUBLISHED";
    private static final int MAX_TASKS = 200;
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TaskMapper taskMapper;
    private final UserMapper userMapper;
    private final NotificationService notificationService;

    /** 扫描 now ~ now+aheadHours 内截止的任务并提醒，返回新增通知条数 */
    public int remind(LocalDateTime now, int aheadHours) {
        List<Task> tasks = taskMapper.selectList(new LambdaQueryWrapper<Task>()
                .eq(Task::getStatus, STATUS_PUBLISHED)
                .gt(Task::getDeadline, now)
                .le(Task::getDeadline, now.plusHours(aheadHours))
                .orderByAsc(Task::getDeadline)
                .last("LIMIT " + MAX_TASKS));
        int created = 0;
        for (Task task : tasks) {
            if (task.getClassId() == null) {
                continue;
            }
            String link = "/tasks/" + task.getId() + "/submit";
            String content = "《" + task.getTitle() + "》将于 "
                    + task.getDeadline().format(TIME_FORMAT) + " 截止，请及时提交作业";
            try {
                Set<Long> reminded = notificationService.receiversOf(TYPE_DEADLINE, link);
                for (Long studentId : userMapper.selectStudentIdsByClassId(task.getClassId())) {
                    if (reminded.contains(studentId)) {
                        continue;
                    }
                    notificationService.notify(
                            studentId, TYPE_DEADLINE, "任务即将截止", content, link);
                    created++;
                }
            } catch (Exception e) {
                log.warn("截止提醒发送失败（不影响主流程）: taskId={} err={}",
                        task.getId(), e.getMessage());
            }
        }
        return created;
    }
}
