package com.aies.mapper;

import com.aies.entity.ChatGroupRead;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 班级群聊已读游标 Mapper：只前进不后退的幂等 upsert。
 */
@Mapper
public interface ChatGroupReadMapper extends BaseMapper<ChatGroupRead> {

    /** 首次插入游标，重复打开会话则取较大值推进（并发打开同一群不会回退） */
    @Insert("""
            INSERT INTO chat_group_read (user_id, class_id, last_read_id, update_time)
            VALUES (#{userId}, #{classId}, #{lastReadId}, NOW())
            ON DUPLICATE KEY UPDATE
                last_read_id = GREATEST(last_read_id, VALUES(last_read_id)),
                update_time = NOW()
            """)
    int upsert(@Param("userId") long userId,
               @Param("classId") long classId,
               @Param("lastReadId") long lastReadId);
}
