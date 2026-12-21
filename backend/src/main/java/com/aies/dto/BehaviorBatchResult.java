package com.aies.dto;

/**
 * 批量埋点上报结果（遥测永远返回 200，前端据此静默处理）。
 *
 * @param accepted   实际写入条数
 * @param duplicated 幂等键重复被忽略的条数
 * @param dropped    白名单校验不通过被丢弃的条数
 * @param throttled  是否触发单用户每分钟限流（整批丢弃）
 * @param retryable 存储故障时允许客户端按原幂等键重试
 * @param serverTime 服务端时间，便于前端校正时钟
 */
public record BehaviorBatchResult(int accepted, int duplicated, int dropped,
                                  boolean throttled, String serverTime, boolean retryable) {
    public BehaviorBatchResult(int accepted, int duplicated, int dropped, boolean throttled, String serverTime) {
        this(accepted, duplicated, dropped, throttled, serverTime, false);
    }
}
