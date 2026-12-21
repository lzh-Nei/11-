package com.aies.model;

import lombok.Data;

/**
 * 班级群未读数投影（chat_group_message 按 class_id 聚合）。
 */
@Data
public class GroupUnreadCount {

    private Long classId;

    private Long unread;
}
