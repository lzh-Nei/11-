-- V11：行为埋点保留期清理按 create_time 范围删除
-- 既有索引均以 user_id/object_type/event_type 前导，无法支撑 WHERE create_time < ? 的每日清理，
-- 补单列索引避免清理任务退化为全表扫描。
CREATE INDEX `idx_behavior_create_time` ON `behavior_event` (`create_time`);
