-- V21：管理员开通在线聊天（chat:use），可在消息模块与全部启用教师一对一沟通。
-- 权限点 chat:use 已由 V1 种子创建（id=26），此处仅补 ADMIN 角色映射，重复执行安全。
INSERT INTO `sys_role_permission` (`role_id`, `perm_id`)
SELECT r.id, p.id
FROM `sys_role` r
JOIN `sys_permission` p
WHERE r.role_code = 'ADMIN'
  AND p.perm_code = 'chat:use'
  AND NOT EXISTS (
    SELECT 1 FROM `sys_role_permission` rp
    WHERE rp.role_id = r.id AND rp.perm_id = p.id
  );
