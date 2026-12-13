-- 检索增量同步依赖变更时间戳：task 表补齐 update_time（evaluation_result/sys_user 已具备，submission 按 create_time 同步）
ALTER TABLE `task`
  ADD COLUMN `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间' AFTER `create_time`;
