package com.aies.mapper;

import com.aies.entity.Notification;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 站内通知 Mapper：未读计数与全部已读走直写 SQL，列表复用条件构造。
 */
@Mapper
public interface NotificationMapper extends BaseMapper<Notification> {

    /**
     * 统计当前用户的未读通知。
     *
     * @param userId 用户编号
     * @return 该用户的未读通知数
     */
    @Select("SELECT COUNT(*) FROM notification WHERE user_id = #{userId} AND read_flag = 0")
    long countUnread(@Param("userId") long userId);

    /**
     * 截止提醒幂等：一次取回同一类型+链接已触达的接收人，避免按学生逐个计数
     *
     * @param type 类型筛选条件
     * @param link 通知跳转地址
     * @return 已收到同类通知的用户编号
     */
    @Select("SELECT user_id FROM notification WHERE type = #{type} AND link = #{link}")
    List<Long> selectReceiverIdsByTypeAndLink(@Param("type") String type,
                                              @Param("link") String link);

    /**
     * 批量更新本用户的未读通知。
     *
     * @param userId 用户编号
     * @return 本次标为已读的行数
     */
    @Update("""
            UPDATE notification SET read_flag = 1
            WHERE user_id = #{userId} AND read_flag = 0
            """)
    int markAllRead(@Param("userId") long userId);
}
