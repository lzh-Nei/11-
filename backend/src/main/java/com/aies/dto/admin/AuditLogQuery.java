package com.aies.dto.admin;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

/**
 * 审计日志检索条件（查询串绑定用，分页与排序之外的字段集合）。
 */
@Data
public class AuditLogQuery {

    /** 模块名 */
    private String module;

    /** 动作类型 */
    private String action;

    /** 关键字（操作人/描述模糊匹配） */
    private String keyword;

    /** 操作人 */
    private String operator;

    /** 起始时间（ISO 日期时间） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime start;

    /** 结束时间（ISO 日期时间） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime end;

    /** 排序字段（服务端白名单） */
    private String sortBy;

    /** 排序方向（asc/desc） */
    private String sortOrder;
}
