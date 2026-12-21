package com.aies.mapper;

import com.aies.entity.ChatGroupMessage;
import com.aies.model.GroupUnreadCount;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 班级群聊消息 Mapper：群历史走 MyBatis-Plus 条件构造，最后消息/未读/已读统计走聚合 SQL。
 */
@Mapper
public interface ChatGroupMessageMapper extends BaseMapper<ChatGroupMessage> {

    /**
     * 每个班级群最后一条消息，用于会话列表预览
     *
     * @param classIds 待查询的班级编号集合
     * @return 各班级最后一条消息
     */
    @Select("""
            <script>
            SELECT m.* FROM chat_group_message m
            JOIN (
                SELECT MAX(id) AS id FROM chat_group_message
                WHERE class_id IN
                <foreach collection="classIds" item="cid" open="(" separator="," close=")">#{cid}</foreach>
                GROUP BY class_id
            ) latest ON latest.id = m.id
            </script>
            """)
    List<ChatGroupMessage> selectLatestPerClass(@Param("classIds") List<Long> classIds);

    /**
     * 按班级聚合未读数：游标之后的他人消息（本人发送不计未读）
     *
     * @param me 当前用户编号
     * @param classIds 待查询的班级编号集合
     * @return 各班级未读消息计数
     */
    @Select("""
            <script>
            SELECT g.class_id AS classId, COUNT(*) AS unread
            FROM chat_group_message g
            LEFT JOIN chat_group_read r ON r.class_id = g.class_id AND r.user_id = #{me}
            WHERE g.class_id IN
            <foreach collection="classIds" item="cid" open="(" separator="," close=")">#{cid}</foreach>
              AND g.id &gt; COALESCE(r.last_read_id, 0)
              AND g.sender_id &lt;&gt; #{me}
            GROUP BY g.class_id
            </script>
            """)
    List<GroupUnreadCount> selectUnreadByClass(@Param("me") long me,
                                               @Param("classIds") List<Long> classIds);

    /**
     * 班级群最大消息 id（已读游标推进目标）
     *
     * @param classId 班级编号
     * @return 群内最大消息编号，无消息时为空
     */
    @Select("SELECT MAX(id) FROM chat_group_message WHERE class_id = #{classId}")
    Long selectMaxId(@Param("classId") long classId);

    /**
     * 游标到 maxId 之间的他人消息数（本次已读清空条数）
     *
     * @param me 当前用户编号
     * @param classId 班级编号
     * @param maxId 统计截止的群消息编号，包含该条
     * @return 截至指定消息的未读条数
     */
    @Select("""
            SELECT COUNT(*)
            FROM chat_group_message g
            LEFT JOIN chat_group_read r ON r.class_id = g.class_id AND r.user_id = #{me}
            WHERE g.class_id = #{classId}
              AND g.id > COALESCE(r.last_read_id, 0)
              AND g.id <= #{maxId}
              AND g.sender_id <> #{me}
            """)
    int countUnreadBefore(@Param("me") long me,
                          @Param("classId") long classId,
                          @Param("maxId") long maxId);
}
