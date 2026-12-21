package com.aies.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.aies.entity.User;
import com.aies.model.ClassStudentCount;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 用户数据访问。
 *
 * <p>基础 CRUD 由 MyBatis-Plus 的 BaseMapper 提供，
 * 下面两个方法是登录/注册/重置密码用到的查询与更新。</p>
 */
public interface UserMapper extends BaseMapper<User> {

    /**
     * 按登录名查找用户。
     *
     * @param username 登录名
     * @return 登录名匹配的用户
     */
    @Select("SELECT * FROM sys_user WHERE username = #{username} LIMIT 1")
    User selectByUsername(@Param("username") String username);

    /**
     * 保存新的密码摘要。
     *
     * @param id 记录主键
     * @param password 已编码的密码
     * @return 成功更新的行数
     */
    @Update("UPDATE sys_user SET password = #{password}, first_login = 0, update_time = NOW() "
            + "WHERE id = #{id}")
    int updatePassword(@Param("id") Long id, @Param("password") String password);

    /**
     * 报表提交率分母：按班级统计启用状态的学生数
     *
     * @param classIds 待查询的班级编号集合
     * @return 各班学生人数
     */
    @Select("<script>"
            + "SELECT u.class_id AS classId, COUNT(*) AS studentCount FROM sys_user u "
            + "JOIN sys_user_role ur ON ur.user_id = u.id "
            + "JOIN sys_role r ON r.id = ur.role_id "
            + "WHERE r.role_code = 'STUDENT' AND u.status = 1 AND u.class_id IN "
            + "<foreach collection='classIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "GROUP BY u.class_id"
            + "</script>")
    List<ClassStudentCount> countStudentsByClassIds(@Param("classIds") List<Long> classIds);

    /**
     * 截止提醒接收人：班级内启用状态的学生 id
     *
     * @param classId 班级编号
     * @return 该班的学生编号
     */
    @Select("SELECT u.id FROM sys_user u "
            + "JOIN sys_user_role ur ON ur.user_id = u.id "
            + "JOIN sys_role r ON r.id = ur.role_id "
            + "WHERE r.role_code = 'STUDENT' AND u.status = 1 AND u.class_id = #{classId}")
    List<Long> selectStudentIdsByClassId(@Param("classId") long classId);

    /**
     * 在线聊天：按角色编码取启用用户（排除自身，按姓名排序），管理员/教师的对端集合一次查询取全
     *
     * @param roleCode 角色编码
     * @param excludeId 需要排除的用户编号
     * @return 符合角色和排除条件的用户
     */
    @Select("SELECT u.* FROM sys_user u "
            + "JOIN sys_user_role ur ON ur.user_id = u.id "
            + "JOIN sys_role r ON r.id = ur.role_id "
            + "WHERE r.role_code = #{roleCode} AND u.status = 1 AND u.id <> #{excludeId} "
            + "ORDER BY u.real_name")
    List<User> selectUsersByRoleCode(@Param("roleCode") String roleCode,
                                     @Param("excludeId") long excludeId);
}
