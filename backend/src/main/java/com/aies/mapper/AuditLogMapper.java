package com.aies.mapper;

import com.aies.entity.AuditLog;
import com.aies.model.AuditCountRow;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/**
 * 审计日志Mapper（业务侧仅INSERT+SELECT——S-09仅追加红线，不提供业务update；
 * 唯一的DELETE是按保留期清理 {@code AuditRetentionService}，生产由DBA对业务账号
 * 收回UPDATE权限以固化不可篡改）。
 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLog> {

    /**
     * 审计概览聚合：总量/今日/近24h 一条SQL取全，避免三次全表 COUNT
     *
     * @return 审计记录总数及近期统计
     */
    @Select("""
            SELECT COUNT(*) AS total,
                   COUNT(CASE WHEN create_time >= CURDATE() THEN 1 END) AS today,
                   COUNT(CASE WHEN create_time >= NOW() - INTERVAL 24 HOUR THEN 1 END) AS last24h
            FROM audit_log
            """)
    AuditCountRow selectOverview();
}
