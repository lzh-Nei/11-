package com.aies.search;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 检索命中项（对外契约：id/type/title/snippet/url/score/meta）。
 *
 * <p>content/ownerId/classId/studentId/status/updatedAt 仅用于 ES 建索引与权限过滤，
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
    /** 相关性得分（MySQL MATCH 近似 BM25 / ES _score） */
    private double score;
    /** 展示用元数据（className/taskTitle/studentName/status/totalScore） */
    @Builder.Default
    private Map<String, Object> meta = new LinkedHashMap<>();

    @JsonIgnore
    private String content;
    /** 归属教师（教师可见性：本人创建/本人班级） */
    @JsonIgnore
    private Long ownerId;
    @JsonIgnore
    private Long classId;
    /** 归属学生（学生可见性：仅本人提交/评价） */
    @JsonIgnore
    private Long studentId;
    @JsonIgnore
    private String status;
    @JsonIgnore
    private String updatedAt;
}
