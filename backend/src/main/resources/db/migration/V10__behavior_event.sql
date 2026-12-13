-- V10：行为埋点原始事件（阶段一：推荐与检索效果的数据底座）
-- 红线：只存"谁、在什么场景、对什么对象、做了什么"，不存正文/评语/分数/IP/UA
CREATE TABLE IF NOT EXISTS `behavior_event` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint NOT NULL COMMENT '行为主体 sys_user.id',
  `client_event_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '客户端幂等ID(UUID)',
  `event_type` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'PAGE_VIEW/SEARCH/SEARCH_CLICK/TASK_VIEW/SUBMISSION_VIEW/EVALUATION_VIEW/SUBMIT/RECOMMEND_IMPRESSION/RECOMMEND_CLICK/RECOMMEND_CLOSE',
  `scene` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '' COMMENT 'search/task_detail/student_home/evaluation/recommend/页面名',
  `object_type` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'none' COMMENT 'task/submission/evaluation/user/keyword/none',
  `object_id` bigint DEFAULT NULL COMMENT '对象主键（keyword 类型为空）',
  `keyword` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '搜索词（超长截断，与 /api/search 的 64 上限一致）',
  `class_id` bigint DEFAULT NULL COMMENT '事件发生时所属班级快照',
  `extra` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '白名单扩展(JSON)：path/resultCount/tookMs/position/recommendScene',
  `occur_time` datetime NOT NULL COMMENT '客户端发生时间',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '服务端入库时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_behavior_client` (`user_id`,`client_event_id`),
  KEY `idx_behavior_user_time` (`user_id`,`create_time`),
  KEY `idx_behavior_obj` (`object_type`,`object_id`,`create_time`),
  KEY `idx_behavior_type_time` (`event_type`,`create_time`),
  CONSTRAINT `fk_behavior_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='行为埋点原始事件';
