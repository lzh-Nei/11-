package com.aies.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 班级群聊消息（V22）：班级学生与班主任/授课教师的群内文本消息。
 *
 * <p>表 chat_group_message；发送人必须是该班成员（学生或 class.teacher_id），由 ChatService 校验。</p>
 */
@Data
@TableName("chat_group_message")
public class ChatGroupMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 班级 class.id */
    private Long classId;

    private Long senderId;

    /** 文本内容（1-1000 字） */
    private String content;

    private LocalDateTime createTime;
}
