package com.aies.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 检索索引文档（DB → ES 写侧统一载体）。
 *
 * <p>uid（type:id）同时作为文档 {@code _id} 与去重键；检索侧仅回读
 * entityType/entityId/title/content/url，ownerId/classId/studentId/status
 * 仅用于权限过滤，不进入对外响应。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SearchDocument {

    /** type:id，如 task:12；对应 ES 文档 _id */
    private String uid;
    /** task/submission/evaluation/user */
    private String entityType;
    private String entityId;
    private String title;
    private String content;
    private String url;
    /** 归属教师（教师可见性） */
    private Long ownerId;
    /** 归属班级（学生可见性） */
    private Long classId;
    /** 归属学生（学生可见性） */
    private Long studentId;
    private String status;
}
