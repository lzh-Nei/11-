package com.aies.common;

/**
 * 推荐缓存失效事件（提交/取消作业后发布）。
 *
 * <p>submission 域零 import 推荐域，经 common 事件解耦；监听侧
 * {@code @TransactionalEventListener(AFTER_COMMIT)} 保证事务提交成功才失效，
 * 提交回滚不会误删缓存。</p>
 *
 * @param userId 学习侧行为主体（推荐缓存的归属用户）
 */
public record RecommendCacheEvictEvent(long userId) {
}
