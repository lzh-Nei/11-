package com.aies.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 打回申请记录，不携带已删除文件内容、分数或存储对象标识。 */
@Data
public class SubmissionReturnVO {
    private Long id;
    private Long taskId;
    private Long studentId;
    private Long submissionId;
    private String taskTitle;
    private String studentName;
    private String reason;
    private String status;
    private String decisionReason;
    private LocalDateTime createTime;
    private LocalDateTime decisionTime;
    private LocalDateTime consumedAt;
}
