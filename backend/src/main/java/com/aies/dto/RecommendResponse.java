package com.aies.dto;

import java.util.List;

/**
 * 推荐结果（GET /api/recommend）。
 *
 * <p>items 为空即"无推荐"，前端隐藏整个推荐位，不展示空态文案。</p>
 *
 * @param scene       场景标识
 * @param generatedAt 结果生成时间
 * @param cached      是否命中 Redis 缓存
 * @param items       推荐项
 */
public record RecommendResponse(String scene, String generatedAt, boolean cached,
                                List<RecommendItemVO> items) {
}
