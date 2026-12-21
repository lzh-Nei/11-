package com.aies.mapper;

import com.aies.dto.TaskOwnerVO;
import com.aies.entity.Task;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 任务数据访问（基础CRUD由 MyBatis-Plus BaseMapper 提供）。
 */
public interface TaskMapper extends BaseMapper<Task> {

    /**
     * 同一任务的提交和打回事务使用同一把数据库行锁，串行校验与写入。
     *
     * @param id 记录主键
     * @return 持有行锁的任务记录
     */
    @Select("SELECT * FROM task WHERE id = #{id} FOR UPDATE")
    Task lockForSubmission(@Param("id") long id);

    /**
     * 统计仍有效的提交。
     *
     * @param taskId 任务编号
     * @param studentId 学生编号
     * @return 未取消的提交数量
     */
    @Select("SELECT COUNT(*) FROM submission WHERE task_id=#{taskId} AND student_id=#{studentId} AND canceled=0")
    long activeSubmissionCount(@Param("taskId") long taskId, @Param("studentId") long studentId);

    /**
     * 查找可用于重新提交的打回申请。
     *
     * @param taskId 任务编号
     * @param studentId 学生编号
     * @return 最近获准且未使用的打回申请编号
     */
    @Select("SELECT id FROM submission_return_request WHERE task_id=#{taskId} AND student_id=#{studentId}"
            + " AND status='APPROVED' AND consumed_at IS NULL ORDER BY id DESC LIMIT 1")
    Long availableReturn(@Param("taskId") long taskId, @Param("studentId") long studentId);

    /**
     * 仅核销已批准且尚未使用的申请。
     *
     * @param id 记录主键
     * @return 成功核销的行数，重复操作返回零
     */
    @Update("UPDATE submission_return_request SET consumed_at=NOW() WHERE id=#{id}"
            + " AND status='APPROVED' AND consumed_at IS NULL")
    int consumeReturn(@Param("id") long id);

    /**
     * 筛选可重新提交的任务。
     *
     * @param studentId 学生编号
     * @param taskIds 候选任务编号集合
     * @return 允许重新提交的任务编号
     */
    @Select("<script>SELECT DISTINCT task_id FROM submission_return_request WHERE student_id=#{studentId}"
            + " AND status='APPROVED' AND consumed_at IS NULL AND task_id IN "
            + "<foreach collection='taskIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<Long> availableReturnTasks(@Param("studentId") long studentId, @Param("taskIds") List<Long> taskIds);


    /**
     * 班级归属校验用（S-05：教师创建任务须绑定本人班级，UC-10前置）
     *
     * @param classId 班级编号
     * @return 负责该班级的教师编号
     */
    @Select("SELECT teacher_id FROM class WHERE id = #{classId} LIMIT 1")
    Long selectClassTeacher(@Param("classId") Long classId);

    /**
     * 班级码→班级ID（UC-43注册绑定，A-08；无效→30011）
     *
     * @param classCode 班级编码
     * @return 匹配编码的班级编号
     */
    @Select("SELECT id FROM class WHERE class_code = #{classCode} LIMIT 1")
    Long selectClassIdByCode(@Param("classCode") String classCode);

    /**
     * 教师视角提交统计（UC-13：详情含提交数；submission 表 V3 迁移）
     *
     * @param taskId 任务编号
     * @return 任务对应的提交数
     */
    @Select("SELECT COUNT(*) FROM submission WHERE task_id = #{taskId}")
    long countSubmissions(@Param("taskId") Long taskId);

    /**
     * 任务所属班级名与教师名（列表批量装配，单条详情复用）
     *
     * @param taskIds 候选任务编号集合
     * @return 任务与负责人的对应信息
     */
    @Select("<script>"
            + "SELECT t.id AS taskId, c.class_name AS className, "
            + "COALESCE(NULLIF(u.real_name, ''), u.username) AS teacherName "
            + "FROM task t LEFT JOIN class c ON c.id = t.class_id "
            + "LEFT JOIN sys_user u ON u.id = t.teacher_id "
            + "WHERE t.id IN "
            + "<foreach collection='taskIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<TaskOwnerVO> selectOwners(@Param("taskIds") List<Long> taskIds);

    /**
     * 定时关闭：PUBLISHED 且 deadline 已过的任务置 CLOSED（ScheduledMaintenanceService 调用）
     *
     * @param now 本次处理时间
     * @return 本次关闭的任务数
     */
    @Update("""
            UPDATE task SET status = 'CLOSED'
            WHERE status = 'PUBLISHED' AND deadline < #{now}
            """)
    int closeExpiredPublished(@Param("now") LocalDateTime now);

    /**
     * 关闭前取受影响班级：用于失效这些班学生的推荐缓存（关闭后不该再出现在待办里）
     *
     * @param now 本次处理时间
     * @return 存在到期已发布任务的班级编号
     */
    @Select("""
            SELECT DISTINCT class_id FROM task
            WHERE status = 'PUBLISHED' AND deadline < #{now}
            """)
    List<Long> selectExpiredPublishedClassIds(@Param("now") LocalDateTime now);
}
