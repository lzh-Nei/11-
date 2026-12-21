package com.aies.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 五表RBAC数据访问（03-数据库设计 §3.2）。
 *
 * <p>角色/权限查询供 JWT 过滤器鉴权装载（{@code JwtAuthenticationFilter}/{@code JwtService}）使用；
 * 权限集 Redis 缓存（TTL 30min + 变更广播失效）按 03-02 §五 在 UC-32 落地时接入。</p>
 */
public interface RbacMapper {

    /**
     * 按用户查询角色。
     *
     * @param userId 用户编号
     * @return 用户被授予的角色编码
     */
    @Select("SELECT r.role_code FROM sys_role r "
            + "JOIN sys_user_role ur ON ur.role_id = r.id "
            + "WHERE ur.user_id = #{userId} "
            + "ORDER BY CASE r.role_code WHEN 'ADMIN' THEN 0 WHEN 'TEACHER' THEN 1 "
            + "WHEN 'STUDENT' THEN 2 ELSE 3 END, r.id")
    List<String> selectRoleCodes(@Param("userId") Long userId);

    /**
     * 列表批量取角色（避免每行一次查询）：返回 userId/roleCode 两列，服务侧按用户分组
     *
     * @param userIds 用户编号集合
     * @return 用户编号与角色编码的对应记录
     */
    @Select("<script>"
            + "SELECT ur.user_id AS userId, r.role_code AS roleCode FROM sys_role r "
            + "JOIN sys_user_role ur ON ur.role_id = r.id "
            + "WHERE ur.user_id IN "
            + "<foreach collection='userIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<java.util.Map<String, Object>> selectRoleCodesByUserIds(@Param("userIds") List<Long> userIds);

    /**
     * 合并用户各角色的权限。
     *
     * @param userId 用户编号
     * @return 用户经各角色获得的去重权限编码
     */
    @Select("SELECT DISTINCT p.perm_code FROM sys_permission p "
            + "JOIN sys_role_permission rp ON rp.perm_id = p.id "
            + "JOIN sys_user_role ur ON ur.role_id = rp.role_id "
            + "WHERE ur.user_id = #{userId}")
    List<String> selectPermCodes(@Param("userId") Long userId);

    /**
     * 按角色编码查找主键后写入用户角色关联。
     *
     * @param userId 用户编号
     * @param roleCode 角色编码
     * @return 实际写入的行数，角色不存在时为零
     */
    @Insert("INSERT INTO sys_user_role (user_id, role_id) "
            + "SELECT #{userId}, id FROM sys_role WHERE role_code = #{roleCode}")
    int insertUserRole(@Param("userId") Long userId, @Param("roleCode") String roleCode);

    /**
     * 可受理申诉的教师（启用状态，排除原评教师/班主任）
     *
     * @param excludeId 需要排除的用户编号
     * @return 符合条件的教师编号
     */
    @Select("SELECT DISTINCT u.id FROM sys_user u "
            + "JOIN sys_user_role ur ON ur.user_id = u.id "
            + "JOIN sys_role r ON r.id = ur.role_id "
            + "WHERE r.role_code = 'TEACHER' AND u.status = 1 "
            + "AND (#{excludeId} IS NULL OR u.id <> #{excludeId})")
    List<Long> selectAvailableTeacherIds(@Param("excludeId") Long excludeId);
}
