package com.aies.mapper;

import com.aies.entity.Submission;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 提交数据访问（基础CRUD由 MyBatis-Plus BaseMapper 提供）。
 */
public interface SubmissionMapper extends BaseMapper<Submission> {

    /** 仅展示最新有效提交，过去的版本保留至教师批准打回。 */
    String LATEST_ACTIVE = "NOT EXISTS (SELECT 1 FROM submission newer"
            + " WHERE newer.task_id=submission.task_id AND newer.student_id=submission.student_id"
            + " AND newer.canceled=0 AND newer.version_no>submission.version_no)";

    /**
     * 锁定学生在指定任务下的提交，避免并发打回。
     *
     * @param taskId 任务编号
     * @param studentId 学生编号
     * @return 该学生在本任务下被锁定的提交记录
     */
    @Select("SELECT * FROM submission WHERE task_id=#{taskId} AND student_id=#{studentId}"
            + " ORDER BY version_no DESC FOR UPDATE")
    List<Submission> lockStudentTask(@Param("taskId") long taskId, @Param("studentId") long studentId);


    /**
     * 版本号自增依据（uk_task_student_version 唯一键兜底并发重复）
     *
     * @param taskId 任务编号
     * @param studentId 学生编号
     * @return 已用的最大提交版本号
     */
    @Select("SELECT COALESCE(MAX(version_no), 0) FROM submission "
            + "WHERE task_id = #{taskId} AND student_id = #{studentId}")
    int selectMaxVersion(@Param("taskId") long taskId, @Param("studentId") long studentId);

    /**
     * 定时补偿：长时间停留 PENDING（消息丢失）或 QUEUED（消费中断）的提交
     *
     * @param pendingBefore 等待解析的超时界限
     * @param queuedBefore 已入队任务的超时界限
     * @param limit 单次查询上限
     * @return 超过处理时限的提交
     */
    @Select("""
            SELECT * FROM submission
            WHERE canceled = 0
              AND ((parse_status = 'PENDING' AND create_time < #{pendingBefore})
                OR (parse_status = 'QUEUED' AND create_time < #{queuedBefore}))
            ORDER BY id ASC
            LIMIT #{limit}
            """)
    List<Submission> selectStuckParses(@Param("pendingBefore") LocalDateTime pendingBefore,
                                       @Param("queuedBefore") LocalDateTime queuedBefore,
                                       @Param("limit") int limit);
}
