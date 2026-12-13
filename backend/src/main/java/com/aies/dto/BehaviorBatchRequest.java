package com.aies.dto;

import java.util.List;

/**
 * 批量埋点上报请求（前端每 10 条或 3 秒冲刷一次）。
 *
 * @param events 事件列表，服务端最多处理 behavior.max-batch 条
 */
public record BehaviorBatchRequest(List<BehaviorEventRequest> events) {
}
