package com.aies.dto;

import java.util.Map;

/**
 * 单条前端埋点事件（POST /api/behavior/batch 的元素）。
 *
 * @param clientEventId 客户端生成的幂等 ID（UUID），服务端按 (user_id, clientEventId) 去重
 * @param eventType     事件类型，取值见 BehaviorEventService 白名单
 * @param scene         场景标识（search/student_home/recommend/页面名）
 * @param objectType    对象类型（task/submission/evaluation/user/keyword/none）
 * @param objectId      对象主键（keyword 类型为空）
 * @param keyword       搜索词（仅 SEARCH 事件，服务端截断至 64 字符）
 * @param occurTime     客户端发生时间（ISO_LOCAL_DATE_TIME）
 * @param extra         白名单扩展字段（path/resultCount/tookMs/position/recommendScene）
 */
public record BehaviorEventRequest(
        String clientEventId,
        String eventType,
        String scene,
        String objectType,
        Long objectId,
        String keyword,
        String occurTime,
        Map<String, Object> extra) {
}
