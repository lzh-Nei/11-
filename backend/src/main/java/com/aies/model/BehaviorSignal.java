package com.aies.model;

/**
 * 已持久化的行为批次触发信号。
 * @param userId 行为主体
 * @param refreshList 仅影响排序的行为触发列表更新
 * @author Codex
 */
public record BehaviorSignal(long userId, boolean refreshList) {
}
