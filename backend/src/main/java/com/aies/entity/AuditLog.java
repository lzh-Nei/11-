package com.aies.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 审计日志（V4 §7 audit_log，仅追加——S-09不可篡改：业务侧仅INSERT+SELECT，
 * 不提供业务更新/删除；唯一的DELETE是按保留期清理的 AuditRetentionService，
 * 生产由DBA对业务账号收回UPDATE权限）。
 *
 * <p>写入统一走 AdminAuditService（JSON明细 + 脱敏 + 降级）。</p>
 */
@Data
@TableName("audit_log")
public class AuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 操作人 */
    private Long operatorId;

    /** 模块字典：auth/user/task/submission/evaluation/report/system */
    private String module;

    /** 动作（如LOGIN/REVIEW/RE_EVALUATE） */
    private String action;

    /** 操作对象标识（如evaluation:{id}） */
    private String target;

    /** 明细快照（JSON串，脱敏后） */
    private String detail;

    /** 客户端IP（兼容IPv6） */
    private String ip;

    private LocalDateTime createTime;
}
