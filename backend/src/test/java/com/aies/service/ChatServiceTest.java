package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.dto.chat.ChatDtos.ContactVO;
import com.aies.dto.chat.ChatDtos.GroupContactVO;
import com.aies.dto.chat.ChatDtos.GroupMessageVO;
import com.aies.dto.chat.ChatDtos.MessageVO;
import com.aies.dto.chat.ChatDtos.UnreadRow;
import com.aies.entity.ChatGroupMessage;
import com.aies.entity.ChatMessage;
import com.aies.entity.SysClass;
import com.aies.entity.User;
import com.aies.mapper.ChatGroupMessageMapper;
import com.aies.mapper.ChatGroupReadMapper;
import com.aies.mapper.ChatMessageMapper;
import com.aies.mapper.SysClassMapper;
import com.aies.mapper.UserMapper;
import com.aies.model.ClassStudentCount;
import com.aies.model.GroupUnreadCount;
import com.aies.realtime.RealtimeWebSocketHandler;
import com.aies.security.LoginPrincipal;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ChatService 单测（V20/V22）：可达性、历史正序、发送落库+推送、已读，班级群会话与已读游标。
 */
@ExtendWith(MockitoExtension.class)
class ChatServiceTest {

    @Mock
    private ChatMessageMapper chatMessageMapper;
    @Mock
    private ChatGroupMessageMapper chatGroupMessageMapper;
    @Mock
    private ChatGroupReadMapper chatGroupReadMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private SysClassMapper classMapper;
    @Mock
    private RealtimeWebSocketHandler webSocketHandler;
    @Mock
    private NotificationService notificationService;
    @InjectMocks
    private ChatService chatService;

    private final LoginPrincipal studentPrincipal =
            new LoginPrincipal(3L, "jti", "raw", "STUDENT", Long.MAX_VALUE);
    private User student;
    private User teacher;
    private SysClass clazz;

    @BeforeEach
    void setUp() {
        student = new User();
        student.setId(3L);
        student.setRealName("张三");
        student.setClassId(10L);
        student.setStatus(1);

        teacher = new User();
        teacher.setId(2L);
        teacher.setRealName("李老师");
        teacher.setStatus(1);

        clazz = new SysClass();
        clazz.setId(10L);
        clazz.setClassName("软件工程1班");
        clazz.setTeacherId(2L);
    }

    @Test
    void contactsShouldReturnTeacherWithLastMessageAndUnread() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(userMapper.selectById(2L)).thenReturn(teacher);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        ChatMessage last = message(9L, 2L, 3L, "作业已批改", 0, LocalDateTime.now());
        when(chatMessageMapper.selectLatestPerPeer(3L)).thenReturn(List.of(last));
        UnreadRow unread = new UnreadRow();
        unread.setSenderId(2L);
        unread.setUnread(1L);
        when(chatMessageMapper.selectUnreadBySender(3L)).thenReturn(List.of(unread));
        when(webSocketHandler.isOnline(2L)).thenReturn(true);

        List<ContactVO> contacts = chatService.contacts(studentPrincipal);

        assertThat(contacts).hasSize(1);
        ContactVO contact = contacts.get(0);
        assertThat(contact.userId()).isEqualTo(2L);
        assertThat(contact.role()).isEqualTo("TEACHER");
        assertThat(contact.online()).isTrue();
        assertThat(contact.unread()).isEqualTo(1L);
        assertThat(contact.lastContent()).isEqualTo("作业已批改");
    }

    @Test
    void messagesShouldReturnChronologicalOrder() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(userMapper.selectById(2L)).thenReturn(teacher);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        ChatMessage newer = message(12L, 2L, 3L, "第二条", 0, LocalDateTime.now());
        ChatMessage older = message(11L, 3L, 2L, "第一条", 0, LocalDateTime.now());
        when(chatMessageMapper.selectList(any(Wrapper.class))).thenReturn(List.of(newer, older));

        List<MessageVO> messages = chatService.messages(studentPrincipal, 2L, null, 30);

        assertThat(messages).extracting(MessageVO::id).containsExactly(11L, 12L);
        assertThat(messages).extracting(MessageVO::content).containsExactly("第一条", "第二条");
    }

    @Test
    void sendShouldPersistAndPushToBothSides() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(userMapper.selectById(2L)).thenReturn(teacher);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        doAnswer(invocation -> {
            ChatMessage inserted = invocation.getArgument(0);
            inserted.setId(100L);
            return 1;
        }).when(chatMessageMapper).insert(any(ChatMessage.class));

        MessageVO sent = chatService.send(studentPrincipal, 2L, "  老师您好  ");

        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageMapper).insert(captor.capture());
        assertThat(captor.getValue().getContent()).isEqualTo("老师您好");
        assertThat(captor.getValue().getReadFlag()).isZero();
        assertThat(sent.id()).isEqualTo(100L);
        verify(webSocketHandler).sendToUser(eq(2L), eq("chat.message"), any(MessageVO.class));
        verify(webSocketHandler).sendToUser(eq(3L), eq("chat.message"), any(MessageVO.class));
    }

    @Test
    void sendToDisallowedPeerShouldBeForbidden() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        when(userMapper.selectById(2L)).thenReturn(teacher);

        assertThatThrownBy(() -> chatService.send(studentPrincipal, 99L, "你好"))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(40301);
        verify(chatMessageMapper, never()).insert(any(ChatMessage.class));
        verify(webSocketHandler, never()).sendToUser(anyLong(), any(), any());
    }

    @Test
    void markReadShouldReturnUpdatedCount() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(userMapper.selectById(2L)).thenReturn(teacher);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        when(chatMessageMapper.markRead(3L, 2L)).thenReturn(2);

        int updated = chatService.markRead(studentPrincipal, 2L);

        assertThat(updated).isEqualTo(2);
    }

    /** V21：管理员会话列表 = 全部启用教师 */
    @Test
    void adminContactsShouldListAllTeachers() {
        LoginPrincipal adminPrincipal =
                new LoginPrincipal(1L, "jti", "raw", "ADMIN", Long.MAX_VALUE);
        User admin = new User();
        admin.setId(1L);
        admin.setRealName("系统管理员");
        admin.setStatus(1);
        when(userMapper.selectById(1L)).thenReturn(admin);
        when(userMapper.selectUsersByRoleCode("TEACHER", 1L)).thenReturn(List.of(teacher));
        when(chatMessageMapper.selectLatestPerPeer(1L)).thenReturn(List.of());
        when(chatMessageMapper.selectUnreadBySender(1L)).thenReturn(List.of());

        List<ContactVO> contacts = chatService.contacts(adminPrincipal);

        assertThat(contacts).hasSize(1);
        assertThat(contacts.get(0).userId()).isEqualTo(2L);
        assertThat(contacts.get(0).role()).isEqualTo("TEACHER");
    }

    /** 教师视角：角色标签来自可达性规则本身，班级学生标 STUDENT、管理员标 ADMIN */
    @Test
    void teacherContactsShouldLabelStudentsAndAdmins() {
        LoginPrincipal teacherPrincipal =
                new LoginPrincipal(2L, "jti", "raw", "TEACHER", Long.MAX_VALUE);
        User admin = new User();
        admin.setId(1L);
        admin.setRealName("系统管理员");
        admin.setStatus(1);
        when(userMapper.selectById(2L)).thenReturn(teacher);
        when(classMapper.selectList(any(Wrapper.class))).thenReturn(List.of(clazz));
        when(userMapper.selectList(any(Wrapper.class))).thenReturn(List.of(student));
        when(userMapper.selectUsersByRoleCode("ADMIN", 2L)).thenReturn(List.of(admin));
        when(chatMessageMapper.selectLatestPerPeer(2L)).thenReturn(List.of(
                message(21L, 2L, 3L, "收到", 1, LocalDateTime.now())));
        when(chatMessageMapper.selectUnreadBySender(2L)).thenReturn(List.of());

        List<ContactVO> contacts = chatService.contacts(teacherPrincipal);

        assertThat(contacts).hasSize(2);
        assertThat(contacts).filteredOn(item -> item.userId() == 3L)
                .extracting(ContactVO::role).containsExactly("STUDENT");
        assertThat(contacts).filteredOn(item -> item.userId() == 1L)
                .extracting(ContactVO::role).containsExactly("ADMIN");
    }

    /** V21：管理员可向任意启用教师发送消息 */
    @Test
    void adminCanSendToTeacher() {
        LoginPrincipal adminPrincipal =
                new LoginPrincipal(1L, "jti", "raw", "ADMIN", Long.MAX_VALUE);
        User admin = new User();
        admin.setId(1L);
        admin.setRealName("系统管理员");
        admin.setStatus(1);
        when(userMapper.selectById(1L)).thenReturn(admin);
        when(userMapper.selectUsersByRoleCode("TEACHER", 1L)).thenReturn(List.of(teacher));
        doAnswer(invocation -> {
            ChatMessage inserted = invocation.getArgument(0);
            inserted.setId(101L);
            return 1;
        }).when(chatMessageMapper).insert(any(ChatMessage.class));

        MessageVO sent = chatService.send(adminPrincipal, 2L, "请提交本周教学周报");

        assertThat(sent.id()).isEqualTo(101L);
        assertThat(sent.receiverId()).isEqualTo(2L);
        verify(webSocketHandler).sendToUser(eq(2L), eq("chat.message"), any(MessageVO.class));
    }

    /** V22：学生班级群会话 = 本班 + 成员数（学生数 + 教师）+ 未读数 + 最后发言人 */
    @Test
    void studentGroupContactsShouldReturnClassGroup() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        when(chatGroupMessageMapper.selectLatestPerClass(List.of(10L)))
                .thenReturn(List.of(groupMessage(31L, 10L, 2L, "明天交作业", LocalDateTime.now())));
        GroupUnreadCount unread = new GroupUnreadCount();
        unread.setClassId(10L);
        unread.setUnread(2L);
        when(chatGroupMessageMapper.selectUnreadByClass(3L, List.of(10L)))
                .thenReturn(List.of(unread));
        ClassStudentCount students = new ClassStudentCount();
        students.setClassId(10L);
        students.setStudentCount(35);
        when(userMapper.countStudentsByClassIds(List.of(10L))).thenReturn(List.of(students));
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(teacher, student));

        List<GroupContactVO> groups = chatService.groupContacts(studentPrincipal);

        assertThat(groups).hasSize(1);
        GroupContactVO group = groups.get(0);
        assertThat(group.classId()).isEqualTo(10L);
        assertThat(group.className()).isEqualTo("软件工程1班");
        assertThat(group.teacherName()).isEqualTo("李老师");
        assertThat(group.memberCount()).isEqualTo(36);
        assertThat(group.lastContent()).isEqualTo("明天交作业");
        assertThat(group.lastSenderName()).isEqualTo("李老师");
        assertThat(group.unread()).isEqualTo(2L);
    }

    /** V22：教师班级群会话 = 自己任教的全部班级 */
    @Test
    void teacherGroupContactsShouldListTaughtClasses() {
        LoginPrincipal teacherPrincipal =
                new LoginPrincipal(2L, "jti", "raw", "TEACHER", Long.MAX_VALUE);
        when(userMapper.selectById(2L)).thenReturn(teacher);
        when(classMapper.selectList(any(Wrapper.class))).thenReturn(List.of(clazz));
        when(chatGroupMessageMapper.selectLatestPerClass(List.of(10L))).thenReturn(List.of());
        when(chatGroupMessageMapper.selectUnreadByClass(2L, List.of(10L))).thenReturn(List.of());
        when(userMapper.countStudentsByClassIds(List.of(10L))).thenReturn(List.of());
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(teacher));

        List<GroupContactVO> groups = chatService.groupContacts(teacherPrincipal);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).className()).isEqualTo("软件工程1班");
        assertThat(groups.get(0).memberCount()).isEqualTo(1);
    }

    /** V22：管理员不参与班级群（仍走一对一通道） */
    @Test
    void adminHasNoClassGroups() {
        LoginPrincipal adminPrincipal =
                new LoginPrincipal(1L, "jti", "raw", "ADMIN", Long.MAX_VALUE);
        User admin = new User();
        admin.setId(1L);
        admin.setRealName("系统管理员");
        admin.setStatus(1);
        when(userMapper.selectById(1L)).thenReturn(admin);

        assertThat(chatService.groupContacts(adminPrincipal)).isEmpty();
    }

    /** V22：群历史时间正序，并带发送人姓名 */
    @Test
    void groupMessagesShouldReturnChronologicalOrderWithSenderName() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        ChatGroupMessage newer = groupMessage(42L, 10L, 2L, "第二条", LocalDateTime.now());
        ChatGroupMessage older = groupMessage(41L, 10L, 3L, "第一条", LocalDateTime.now());
        when(chatGroupMessageMapper.selectList(any(Wrapper.class)))
                .thenReturn(List.of(newer, older));
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(teacher, student));

        List<GroupMessageVO> messages = chatService.groupMessages(studentPrincipal, 10L, null, 30);

        assertThat(messages).extracting(GroupMessageVO::id).containsExactly(41L, 42L);
        assertThat(messages).extracting(GroupMessageVO::senderName)
                .containsExactly("张三", "李老师");
    }

    /** V22：群消息落库后推送给全体成员（学生 + 教师），内容首尾去空格 */
    @Test
    void sendGroupShouldPersistAndPushToAllMembers() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        when(userMapper.selectStudentIdsByClassId(10L)).thenReturn(List.of(3L, 4L));
        doAnswer(invocation -> {
            ChatGroupMessage inserted = invocation.getArgument(0);
            inserted.setId(200L);
            return 1;
        }).when(chatGroupMessageMapper).insert(any(ChatGroupMessage.class));

        GroupMessageVO sent = chatService.sendGroup(studentPrincipal, 10L, "  大家好  ");

        ArgumentCaptor<ChatGroupMessage> captor = ArgumentCaptor.forClass(ChatGroupMessage.class);
        verify(chatGroupMessageMapper).insert(captor.capture());
        assertThat(captor.getValue().getContent()).isEqualTo("大家好");
        assertThat(captor.getValue().getClassId()).isEqualTo(10L);
        assertThat(sent.id()).isEqualTo(200L);
        assertThat(sent.senderName()).isEqualTo("张三");
        verify(webSocketHandler).sendToUser(eq(3L), eq("chat.group.message"), any(GroupMessageVO.class));
        verify(webSocketHandler).sendToUser(eq(4L), eq("chat.group.message"), any(GroupMessageVO.class));
        verify(webSocketHandler).sendToUser(eq(2L), eq("chat.group.message"), any(GroupMessageVO.class));
    }

    /** V22：非本班学生发群消息一律 40301，且不落库不推送 */
    @Test
    void sendGroupToForeignClassShouldBeForbidden() {
        SysClass other = new SysClass();
        other.setId(11L);
        other.setClassName("软件工程2班");
        other.setTeacherId(2L);
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(11L)).thenReturn(other);

        assertThatThrownBy(() -> chatService.sendGroup(studentPrincipal, 11L, "你好"))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(40301);
        verify(chatGroupMessageMapper, never()).insert(any(ChatGroupMessage.class));
        verify(webSocketHandler, never()).sendToUser(anyLong(), any(), any());
    }

    /** V22：打开班级群推进会读游标，返回本次清空的他人未读条数 */
    @Test
    void markGroupReadShouldAdvanceCursor() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        when(chatGroupMessageMapper.selectMaxId(10L)).thenReturn(55L);
        when(chatGroupMessageMapper.countUnreadBefore(3L, 10L, 55L)).thenReturn(2);

        int cleared = chatService.markGroupRead(studentPrincipal, 10L);

        assertThat(cleared).isEqualTo(2);
        verify(chatGroupReadMapper).upsert(3L, 10L, 55L);
    }

    @Test
    void foreignClassCannotAdvanceReadCursor() {
        SysClass other = new SysClass();
        other.setId(11L);
        other.setTeacherId(2L);
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(11L)).thenReturn(other);
        assertThatThrownBy(() -> chatService.markGroupRead(studentPrincipal, 11L))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(40301);
        verify(chatGroupMessageMapper, never()).selectMaxId(anyLong());
        verify(chatGroupReadMapper, never()).upsert(anyLong(), anyLong(), anyLong());
    }

    /** V22：空群打开不写游标（避免无意义写入） */
    @Test
    void markGroupReadOnEmptyGroupShouldSkipUpsert() {
        when(userMapper.selectById(3L)).thenReturn(student);
        when(classMapper.selectById(10L)).thenReturn(clazz);
        when(chatGroupMessageMapper.selectMaxId(10L)).thenReturn(null);

        int cleared = chatService.markGroupRead(studentPrincipal, 10L);

        assertThat(cleared).isZero();
        verify(chatGroupReadMapper, never()).upsert(anyLong(), anyLong(), anyLong());
    }

    private ChatGroupMessage groupMessage(long id, long classId, long senderId, String content,
                                          LocalDateTime createTime) {
        ChatGroupMessage message = new ChatGroupMessage();
        message.setId(id);
        message.setClassId(classId);
        message.setSenderId(senderId);
        message.setContent(content);
        message.setCreateTime(createTime);
        return message;
    }

    private ChatMessage message(long id, long senderId, long receiverId, String content,
                                int readFlag, LocalDateTime createTime) {
        ChatMessage message = new ChatMessage();
        message.setId(id);
        message.setSenderId(senderId);
        message.setReceiverId(receiverId);
        message.setContent(content);
        message.setReadFlag(readFlag);
        message.setCreateTime(createTime);
        return message;
    }
}
