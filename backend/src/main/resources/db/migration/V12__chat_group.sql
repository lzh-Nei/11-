-- V22：班级群聊（实时聊天由仅一对一扩展为「班级群 + 一对一」）
-- 群成员口径：该班启用学生 + 班主任/授课教师（class.teacher_id）；管理员不加入班级群，仍走既有 1:1 通道。
-- 群消息单独建表，不改动 1:1 的 chat_message 契约；已读用「用户 × 班级」游标（last_read_id），
-- 避免按人逐条写已读标记导致群消息写放大。

CREATE TABLE IF NOT EXISTS `chat_group_message` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `class_id` bigint NOT NULL COMMENT '班级 class.id',
  `sender_id` bigint NOT NULL COMMENT '发送人 sys_user.id',
  `content` varchar(1000) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '文本内容（1-1000字）',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发送时间',
  PRIMARY KEY (`id`),
  KEY `idx_group_class_id` (`class_id`,`id`),
  KEY `idx_group_sender` (`sender_id`),
  CONSTRAINT `fk_group_msg_class` FOREIGN KEY (`class_id`) REFERENCES `class` (`id`),
  CONSTRAINT `fk_group_msg_sender` FOREIGN KEY (`sender_id`) REFERENCES `sys_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='班级群聊消息';

CREATE TABLE IF NOT EXISTS `chat_group_read` (
  `user_id` bigint NOT NULL COMMENT '用户 sys_user.id',
  `class_id` bigint NOT NULL COMMENT '班级 class.id',
  `last_read_id` bigint NOT NULL DEFAULT '0' COMMENT '已读游标 chat_group_message.id',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`user_id`,`class_id`),
  CONSTRAINT `fk_group_read_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`),
  CONSTRAINT `fk_group_read_class` FOREIGN KEY (`class_id`) REFERENCES `class` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='班级群聊已读游标';
