package com.aies.mapper;

import com.aies.model.CountsRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/**
 * 跨表规模统计 Mapper（数据大屏与系统概况共用）。
 *
 * <p>五个总量用一条SQL聚合取全：大屏每15秒轮询该接口，逐表 COUNT 会放大为多次往返。</p>
 */
@Mapper
public interface StatsMapper {

    /**
     * 账号/班级/任务/提交/评价总量
     *
     * @return 各业务对象的数量汇总
     */
    @Select("""
            SELECT (SELECT COUNT(*) FROM sys_user) AS users,
                   (SELECT COUNT(*) FROM `class`) AS classes,
                   (SELECT COUNT(*) FROM task) AS tasks,
                   (SELECT COUNT(*) FROM submission) AS submissions,
                   (SELECT COUNT(*) FROM evaluation_result) AS evaluations
            """)
    CountsRow selectSystemCounts();
}
