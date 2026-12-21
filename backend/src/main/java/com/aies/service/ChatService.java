package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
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
import com.aies.realtime.RealtimeWebSocketHandler;
import com.aies.security.LoginPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 在线聊天（V20/V21/V22）：班级群聊 + 一对一文本消息。
 *
 * <p>一对一（V20/V21）可达性规则：学生只能联系本班 class.teacher_id 对应教师；教师可联系
 * 自己班级的学生以及管理员；管理员可联系全部启用教师。
 * 班级群（V22）成员口径：该班启用学生 + 班主任/授课教师（class.teacher_id），管理员不加入班级群。
 * 服务端在会话列表、历史、发送、已读四处统一校验，越权统一 40301。
 * 新消息先落库，再经 {@link RealtimeWebSocketHandler} 推送给接收方（群消息推送给全体成员）与发送方其他标签页。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatService {

    static final String ROLE_STUDENT = "STUDENT";
    static final String ROLE_TEACHER = "TEACHER";
    static final String ROLE_ADMIN = "ADMIN";
    static final int MAX_CONTENT_LENGTH = 1000;
    static final int MAX_PAGE_SIZE = 50;

    private final ChatMessageMapper chatMessageMapper;
    private final ChatGroupMessageMapper chatGroupMessageMapper;
    private final ChatGroupReadMapper chatGroupReadMapper;
    private final UserMapper userMapper;
    private final SysClassMapper classMapper;
    private final RealtimeWebSocketHandler webSocketHandler;
    private final NotificationService notificationService;

    /** 会话列表：允许联系的对端 + 最后消息 + 未读数 + 在线状态 */
    public List<ContactVO> contacts(LoginPrincipal principal) {
        User me = requireUser(principal.userId());
        List<Peer> peers = allowedPeers(me, principal.role());
        if (peers.isEmpty()) {
            return List.of();
        }
        Map<Long, ChatMessage> latest = new HashMap<>(peers.size());
        for (ChatMessage message : chatMessageMapper.selectLatestPerPeer(me.getId())) {
            latest.put(peerOf(message, me.getId()), message);
        }
        Map<Long, Long> unread = new HashMap<>(peers.size());
        for (UnreadRow row : chatMessageMapper.selectUnreadBySender(me.getId())) {
            if (row.getSenderId() != null) {
                unread.put(row.getSenderId(), row.getUnread() == null ? 0L : row.getUnread());
            }
        }
        return peers.stream()
                .map(peer -> {
                    long peerId = peer.user().getId();
                    ChatMessage last = latest.get(peerId);
                    return new ContactVO(peerId, peer.user().getRealName(), peer.role(),
                            webSocketHandler.isOnline(peerId),
                            last == null ? null : last.getContent(),
                            last == null ? null : last.getCreateTime(),
                            unread.getOrDefault(peerId, 0L));
                })
                .sorted(Comparator.comparing(ContactVO::lastTime,
                                Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder()))
                        .thenComparing(ContactVO::realName, Comparator.nullsLast(String::compareTo)))
                .toList();
    }

    /** 历史消息：按 id 倒序取一页后翻转为时间正序；beforeId 用于加载更早消息 */
    public List<MessageVO> messages(LoginPrincipal principal, long peerId, Long beforeId, int size) {
        User me = requireUser(principal.userId());
        requirePeer(me, principal.role(), peerId);
        int limit = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        LambdaQueryWrapper<ChatMessage> query = new LambdaQueryWrapper<>();
        query.and(w -> w
                .eq(ChatMessage::getSenderId, me.getId())
                .eq(ChatMessage::getReceiverId, peerId)
                .or(x -> x.eq(ChatMessage::getSenderId, peerId)
                        .eq(ChatMessage::getReceiverId, me.getId())));
        if (beforeId != null) {
            query.lt(ChatMessage::getId, beforeId);
        }
        query.orderByDesc(ChatMessage::getId).last("LIMIT " + limit);
        List<ChatMessage> rows = new ArrayList<>(chatMessageMapper.selectList(query));
        Collections.reverse(rows);
        return rows.stream().map(this::toVO).toList();
    }

    private static String validatedText(String content) {
        String text = content == null ? "" : content.trim();
        if (text.isEmpty() || text.length() > MAX_CONTENT_LENGTH) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "消息内容需为1-1000字");
        }
        return text;
    }

    /** 发送消息：校验可达性 → 落库 → WebSocket 推送给双方 */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public MessageVO send(LoginPrincipal principal, long receiverId, String content) {
        User me = requireUser(principal.userId());
        requirePeer(me, principal.role(), receiverId);
        String text = validatedText(content);
        ChatMessage message = new ChatMessage();
        message.setSenderId(me.getId());
        message.setReceiverId(receiverId);
        message.setContent(text);
        message.setReadFlag(0);
        message.setCreateTime(LocalDateTime.now());
        chatMessageMapper.insert(message);

        MessageVO vo = toVO(message);
        webSocketHandler.sendToUser(receiverId, "chat.message", vo);
        // 发送方其他标签页同步；前端按消息 id 去重
        webSocketHandler.sendToUser(me.getId(), "chat.message", vo);
        // 通知中心留痕（角标/列表），失败不影响消息送达
        String preview = text.length() > 60 ? text.substring(0, 60) + "…" : text;
        notificationService.notify(receiverId, "CHAT", "收到新消息", preview, "/messages");
        log.info("聊天消息已发送: from={} to={} id={}", me.getId(), receiverId, message.getId());
        return vo;
    }

    /** 打开会话时把对端发来的未读消息置为已读，返回更新条数 */
    public int markRead(LoginPrincipal principal, long peerId) {
        return markRead(principal, peerId, null);
    }

    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public int markRead(LoginPrincipal principal, long peerId, Long through) {
        User me = requireUser(principal.userId());
        requirePeer(me, principal.role(), peerId);
        int count = through == null ? chatMessageMapper.markRead(me.getId(), peerId)
                : chatMessageMapper.readThrough(me.getId(), peerId, through);
        if (count > 0) {
            webSocketHandler.sendToUser(me.getId(), "chat.read", Map.of("kind", "peer", "id", peerId));
        }
        return count;
    }

    /** 班级群会话列表：可参与的班级 + 最后消息 + 未读数 + 成员数 */
    public List<GroupContactVO> groupContacts(LoginPrincipal principal) {
        User me = requireUser(principal.userId());
        List<SysClass> classes = accessibleClasses(me, principal.role());
        if (classes.isEmpty()) {
            return List.of();
        }
        List<Long> classIds = classes.stream().map(SysClass::getId).toList();
        Map<Long, ChatGroupMessage> latest = new HashMap<>(classes.size());
        chatGroupMessageMapper.selectLatestPerClass(classIds)
                .forEach(message -> latest.put(message.getClassId(), message));
        Map<Long, Long> unread = new HashMap<>(classes.size());
        chatGroupMessageMapper.selectUnreadByClass(me.getId(), classIds).forEach(row -> {
            if (row.getClassId() != null) {
                unread.put(row.getClassId(), row.getUnread() == null ? 0L : row.getUnread());
            }
        });
        Map<Long, Integer> studentCounts = new HashMap<>(classes.size());
        userMapper.countStudentsByClassIds(classIds)
                .forEach(row -> studentCounts.put(row.getClassId(), row.getStudentCount()));
        Map<Long, String> senderNames = userNames(latest.values().stream()
                .map(ChatGroupMessage::getSenderId).collect(Collectors.toSet()));
        Map<Long, String> teacherNames = userNames(classes.stream()
                .map(SysClass::getTeacherId).filter(Objects::nonNull).collect(Collectors.toSet()));
        return classes.stream()
                .map(clazz -> {
                    ChatGroupMessage last = latest.get(clazz.getId());
                    int memberCount = studentCounts.getOrDefault(clazz.getId(), 0)
                            + (clazz.getTeacherId() == null ? 0 : 1);
                    return new GroupContactVO(clazz.getId(), clazz.getClassName(),
                            clazz.getTeacherId() == null ? null : teacherNames.get(clazz.getTeacherId()),
                            memberCount,
                            last == null ? null : last.getContent(),
                            last == null ? null : senderNames.get(last.getSenderId()),
                            last == null ? null : last.getCreateTime(),
                            unread.getOrDefault(clazz.getId(), 0L));
                })
                .sorted(Comparator.comparing(GroupContactVO::lastTime,
                                Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder()))
                        .thenComparing(GroupContactVO::className, Comparator.nullsLast(String::compareTo)))
                .toList();
    }

    /** 班级群历史：按 id 倒序取一页后翻转为时间正序；beforeId 用于加载更早消息 */
    public List<GroupMessageVO> groupMessages(LoginPrincipal principal, long classId,
                                              Long beforeId, int size) {
        User me = requireUser(principal.userId());
        requireGroupMember(me, principal.role(), classId);
        int limit = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        LambdaQueryWrapper<ChatGroupMessage> query = new LambdaQueryWrapper<>();
        query.eq(ChatGroupMessage::getClassId, classId);
        if (beforeId != null) {
            query.lt(ChatGroupMessage::getId, beforeId);
        }
        query.orderByDesc(ChatGroupMessage::getId).last("LIMIT " + limit);
        List<ChatGroupMessage> rows = new ArrayList<>(chatGroupMessageMapper.selectList(query));
        Collections.reverse(rows);
        Map<Long, String> names = userNames(rows.stream()
                .map(ChatGroupMessage::getSenderId).collect(Collectors.toSet()));
        return rows.stream()
                .map(row -> toGroupVO(row, names.get(row.getSenderId())))
                .toList();
    }

    /** 发送群消息：校验成员身份 → 落库 → 推送给全体成员（含发送人其他标签页） */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public GroupMessageVO sendGroup(LoginPrincipal principal, long classId, String content) {
        User me = requireUser(principal.userId());
        SysClass clazz = requireGroupMember(me, principal.role(), classId);
        String text = validatedText(content);
        ChatGroupMessage message = new ChatGroupMessage();
        message.setClassId(classId);
        message.setSenderId(me.getId());
        message.setContent(text);
        message.setCreateTime(LocalDateTime.now());
        chatGroupMessageMapper.insert(message);

        GroupMessageVO vo = toGroupVO(message, me.getRealName());
        // 群消息不写通知中心：每位成员一条通知会造成刷屏与批量写入，未读统一由群已读游标统计
        groupMemberIds(clazz).forEach(memberId ->
                webSocketHandler.sendToUser(memberId, "chat.group.message", vo));
        log.info("班级群消息已发送: class={} from={} id={}", classId, me.getId(), message.getId());
        return vo;
    }

    /** 打开班级群时推进已读游标，返回本次清空的他人未读条数 */
    public int markGroupRead(LoginPrincipal principal, long classId) {
        return markGroupRead(principal, classId, null);
    }

    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public int markGroupRead(LoginPrincipal principal, long classId, Long through) {
        User me = requireUser(principal.userId());
        requireGroupMember(me, principal.role(), classId);
        Long maxId = chatGroupMessageMapper.selectMaxId(classId);
        if (maxId == null) {
            return 0;
        }
        if (through != null) {
            maxId = Math.min(through, maxId);
        }
        int unread = chatGroupMessageMapper.countUnreadBefore(me.getId(), classId, maxId);
        chatGroupReadMapper.upsert(me.getId(), classId, maxId);
        if (unread > 0) {
            webSocketHandler.sendToUser(me.getId(), "chat.read", Map.of("kind", "group", "id", classId));
        }
        return unread;
    }

    /** 班级群可达范围：学生看本班、教师看自己任教的班级；管理员不参与班级群 */
    private List<SysClass> accessibleClasses(User me, String role) {
        if (ROLE_STUDENT.equals(role)) {
            if (me.getClassId() == null) {
                return List.of();
            }
            SysClass clazz = classMapper.selectById(me.getClassId());
            return clazz == null ? List.of() : List.of(clazz);
        }
        if (ROLE_TEACHER.equals(role)) {
            return classMapper.selectList(new LambdaQueryWrapper<SysClass>()
                    .eq(SysClass::getTeacherId, me.getId()));
        }
        return List.of();
    }

    public Set<Long> groupPeers(LoginPrincipal principal, long classId) {
        User me = requireUser(principal.userId());
        SysClass clazz = requireGroupMember(me, principal.role(), classId);
        Set<Long> ids = groupMemberIds(clazz);
        ids.remove(me.getId());
        return ids;
    }

    /** 班级群成员校验：学生须属于该班，教师须是该班 class.teacher_id；其余一律 40301 */
    private SysClass requireGroupMember(User me, String role, long classId) {
        SysClass clazz = classMapper.selectById(classId);
        if (clazz == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        boolean student = ROLE_STUDENT.equals(role)
                && Objects.equals(clazz.getId(), me.getClassId());
        boolean teacher = ROLE_TEACHER.equals(role)
                && Objects.equals(clazz.getTeacherId(), me.getId());
        if (!student && !teacher) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return clazz;
    }

    /** 群成员 = 班级启用学生 + 班主任/授课教师 */
    private Set<Long> groupMemberIds(SysClass clazz) {
        Set<Long> ids = new HashSet<>(userMapper.selectStudentIdsByClassId(clazz.getId()));
        if (clazz.getTeacherId() != null) {
            ids.add(clazz.getTeacherId());
        }
        return ids;
    }

    /** 批量取用户姓名（群消息按 senderId 展示发言人） */
    private Map<Long, String> userNames(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>(ids.size());
        userMapper.selectBatchIds(ids).forEach(user -> names.put(user.getId(), user.getRealName()));
        return names;
    }

    private GroupMessageVO toGroupVO(ChatGroupMessage message, String senderName) {
        return new GroupMessageVO(message.getId(), message.getClassId(), message.getSenderId(),
                senderName, message.getContent(), message.getCreateTime());
    }

    /** 可达性规则：返回对端用户与其展示角色，会话列表与越权校验共用同一份规则 */
    private List<Peer> allowedPeers(User me, String role) {
        if (ROLE_STUDENT.equals(role)) {
            if (me.getClassId() == null) {
                return List.of();
            }
            SysClass clazz = classMapper.selectById(me.getClassId());
            if (clazz == null) {
                return List.of();
            }
            List<Peer> peers = new ArrayList<>();
            if (clazz.getTeacherId() != null && !Objects.equals(clazz.getTeacherId(), me.getId())) {
                User teacher = userMapper.selectById(clazz.getTeacherId());
                if (teacher != null && Integer.valueOf(1).equals(teacher.getStatus())) {
                    peers.add(new Peer(teacher, ROLE_TEACHER));
                }
            }
            List<Long> classmates = userMapper.selectStudentIdsByClassId(clazz.getId()).stream()
                    .filter(id -> !Objects.equals(id, me.getId())).toList();
            if (!classmates.isEmpty()) {
                userMapper.selectBatchIds(classmates).forEach(user -> peers.add(new Peer(user, ROLE_STUDENT)));
            }
            return peers;
        }
        if (ROLE_ADMIN.equals(role)) {
            // 管理员：消息模块可联系全部启用教师
            return usersByRole(ROLE_TEACHER, me.getId());
        }
        if (ROLE_TEACHER.equals(role)) {
            List<SysClass> classes = classMapper.selectList(new LambdaQueryWrapper<SysClass>()
                    .eq(SysClass::getTeacherId, me.getId()));
            List<Peer> peers = new ArrayList<>();
            if (!classes.isEmpty()) {
                Set<Long> classIds = classes.stream().map(SysClass::getId).collect(Collectors.toSet());
                userMapper.selectList(new LambdaQueryWrapper<User>()
                                .in(User::getClassId, classIds)
                                .eq(User::getStatus, 1)
                                .orderByAsc(User::getRealName))
                        .forEach(student -> peers.add(new Peer(student, ROLE_STUDENT)));
            }
            // 教师可接收/回复管理员发起的会话
            peers.addAll(usersByRole(ROLE_ADMIN, me.getId()));
            return peers;
        }
        return List.of();
    }

    /** 按角色取启用用户（排除自身），角色标签即角色编码 */
    private List<Peer> usersByRole(String roleCode, long excludeId) {
        return userMapper.selectUsersByRoleCode(roleCode, excludeId).stream()
                .map(user -> new Peer(user, roleCode))
                .toList();
    }

    private void requirePeer(User me, String role, long peerId) {
        boolean allowed = allowedPeers(me, role).stream()
                .anyMatch(peer -> peer.user().getId() != null && peer.user().getId() == peerId);
        if (!allowed) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private User requireUser(long userId) {
        User user = userMapper.selectById(userId);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    private long peerOf(ChatMessage message, long me) {
        return message.getSenderId() == me ? message.getReceiverId() : message.getSenderId();
    }

    private MessageVO toVO(ChatMessage message) {
        return new MessageVO(message.getId(), message.getSenderId(), message.getReceiverId(),
                message.getContent(), Integer.valueOf(1).equals(message.getReadFlag()),
                message.getCreateTime());
    }

    /**
     * 可达对端：用户本体 + 展示角色（学生看教师、管理员看教师，教师区分管理员与班级学生）
     *
     * @param user 聊天对象
     * @param role 角色代码
     */
    private record Peer(User user, String role) {
    }
}
