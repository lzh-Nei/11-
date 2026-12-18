package com.aies.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 班级群聊已读游标（V22）：每个用户对每个班级群记录已读到的最后一条消息 id。
 *
 * <p>表 chat_group_read；主键为 (user_id, class_id)，未读 = id 大于游标的他人消息数。</p>
 */
@Data
@TableName("chat_group_read")
public class ChatGroupRead {

    private Long userId;

    private Long classId;

    /** 已读游标 chat_group_message.id，0 表示从未读过 */
    private Long lastReadId;

    private LocalDateTime updateTime;
}
