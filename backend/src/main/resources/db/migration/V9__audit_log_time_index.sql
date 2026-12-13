-- 审计日志按时间检索：概览统计、近7日趋势与保留期清理都以 create_time 为条件，
-- 现有 idx_operator_time(operator_id, create_time) 无法覆盖 create_time 前缀，这里补单列索引。
ALTER TABLE `audit_log` ADD KEY `idx_audit_time` (`create_time`);
