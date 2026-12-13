package com.aies.dto;

/**
 * 推荐项（对外契约）：前端只展示 title/subtitle/reason，排序由服务端 SQL 决定。
 *
 * @param objectType 对象类型（阶段一固定 task）
 * @param objectId   对象主键
 * @param title      标题
 * @param subtitle   副标题（截止时间/状态等）
 * @param url        站内跳转路径
 * @param reason     可解释推荐理由（展示）
 * @param reasonCode 理由码（DUE_SOON/NOT_SUBMITTED/SAME_COURSE/SAME_TEACHER/RELATED/FALLBACK）
 */
public record RecommendItemVO(String objectType, Long objectId, String title, String subtitle,
                              String url, String reason, String reasonCode) {
}
