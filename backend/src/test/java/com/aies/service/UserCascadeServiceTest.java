package com.aies.service;

import com.aies.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 校验强制删除时的聊天影响预览和外键清理顺序。 */
class UserCascadeServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UserCascadeService service = new UserCascadeService(jdbc);

    @Test
    void previewCountsBothDirectionsAndIncludesGroupsOnce() {
        User user = new User();
        user.setId(9L);
        when(jdbc.queryForList("SELECT id FROM `class` WHERE teacher_id=?", Long.class, 9L))
                .thenReturn(List.of(11L));
        when(jdbc.queryForObject("SELECT COUNT(*) FROM chat_message WHERE sender_id=? OR receiver_id=?",
                Long.class, 9L, 9L)).thenReturn(3L);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM chat_group_message WHERE sender_id=? OR class_id IN (?)",
                Long.class, 9L, 11L)).thenReturn(5L);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM chat_group_read WHERE user_id=? OR class_id IN (?)",
                Long.class, 9L, 11L)).thenReturn(2L);

        var impact = service.impact(user, List.of("TEACHER"), false, "");
        assertThat(impact.directMessages()).isEqualTo(3);
        assertThat(impact.groupMessages()).isEqualTo(5);
        assertThat(impact.groupReads()).isEqualTo(2);
        assertThat(impact.totalRecords()).isEqualTo(11);
    }

    @Test
    void clearsChatReferencesBeforeRemovingTeacherAndOwnedClasses() {
        when(jdbc.queryForList("SELECT id FROM `class` WHERE teacher_id=?", Long.class, 9L))
                .thenReturn(List.of(11L));
        service.forceDelete(9L);
        var order = inOrder(jdbc);
        order.verify(jdbc).update("DELETE FROM chat_message WHERE sender_id=? OR receiver_id=?", 9L, 9L);
        order.verify(jdbc).update("DELETE FROM chat_group_read WHERE user_id=?", 9L);
        order.verify(jdbc).update("DELETE FROM chat_group_message WHERE sender_id=?", 9L);
        order.verify(jdbc).update("DELETE FROM chat_group_read WHERE class_id IN (?)", 11L);
        order.verify(jdbc).update("DELETE FROM chat_group_message WHERE class_id IN (?)", 11L);
        order.verify(jdbc).update("DELETE FROM `class` WHERE id IN (?)", 11L);
        order.verify(jdbc).update("DELETE FROM sys_user WHERE id=?", 9L);
    }
}
