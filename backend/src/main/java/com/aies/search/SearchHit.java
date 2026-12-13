package com.aies.search;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 检索命中项（对外契约：id/type/title/snippet/url/score）。
 *
 * <p>content/ownerId/classId/studentId/status 仅供 ES 建索引与可见性过滤使用，
 * 通过 {@link JsonIgnore} 保证不进入 API 响应。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SearchHit {

    /** 全局唯一标识：type:id（如 task:12） */
    private String id;
    /** task/submission/evaluation/user */
    private String type;
    private String title;
    /** 摘要原文（前端负责高亮） */
    private String snippet;
    private String url;
    /** 相关性得分（ES _score） */
    private double score;

    @JsonIgnore
    private String content;
    /** 归属教师（教师可见性：本人创建的任务/其下提交与评价） */
    @JsonIgnore
    private Long ownerId;
    /** 归属班级（学生可见性：本班已发布任务） */
    @JsonIgnore
    private Long classId;
    /** 归属学生（学生可见性：仅本人提交/评价） */
    @JsonIgnore
    private Long studentId;
    @JsonIgnore
    private String status;
}
