package com.aies.common;

/**
 * 推荐缓存按班失效事件（任务发布后发布）。
 *
 * <p>任务从 DRAFT 变为 PUBLISHED 时，该班学生的学生待办立即多出一条候选；
 * 登记侧只做一次事件发布，监听侧按班级展开成用户维度逐片失效，避免
 * task 域直接依赖推荐域的缓存键实现。</p>
 *
 * @param classId 任务所属班级（该班学生的推荐缓存需要失效）
 */
public record RecommendClassEvictEvent(long classId) {
}
