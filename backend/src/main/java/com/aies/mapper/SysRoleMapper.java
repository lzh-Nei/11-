package com.aies.mapper;

import com.aies.entity.SysRole;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

/** 角色数据访问（基础CRUD由 MyBatis-Plus BaseMapper 提供）。 */
public interface SysRoleMapper extends BaseMapper<SysRole> {

    /**
     * 在事务内串行处理同一角色的编辑与删除。
     *
     * @param id 角色主键
     * @return 已锁定的角色，角色不存在时返回 null
     */
    @org.apache.ibatis.annotations.Select("SELECT * FROM sys_role WHERE id = #{id} FOR UPDATE")
    SysRole lockRole(@org.apache.ibatis.annotations.Param("id") long id);
}
