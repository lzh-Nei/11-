package com.aies.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 检索命中项（对外契约：id/type/title/snippet/url/score）。
 *
 * <p>检索侧仅回读索引文档的展示字段，摘要由 {@link SearchSnippets} 截取生成。</p>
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
}
