package com.aies.dto;

/**
 * 批量埋点上报结果（遥测永远返回 200，前端据此静默处理）。
 *
 * @param accepted   实际写入条数
 * @param duplicated 幂等键重复被忽略的条数
 * @param dropped    白名单校验不通过被丢弃的条数
 * @param throttled  是否触发单用户每分钟限流（整批丢弃）
 * @param serverTime 服务端时间，便于前端校正时钟
 */
public record BehaviorBatchResult(int accepted, int duplicated, int dropped,
                                  boolean throttled, String serverTime) {
}
