package com.aies.service;

import com.aies.dto.NotificationVO;
import com.aies.entity.Notification;
import com.aies.mapper.NotificationMapper;
import com.aies.realtime.RealtimeWebSocketHandler;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 轻量通知中心：落库 + WebSocket 推送（notification.created）。
 *
 * <p>通知属于旁路能力：任何写入/推送异常都只记日志，绝不向主业务抛出。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    static final int MAX_PAGE_SIZE = 100;

    private final NotificationMapper notificationMapper;
    private final RealtimeWebSocketHandler webSocketHandler;

    /** 写一条通知并实时推送未读数（接收方在线时角标即时更新） */
    public void notify(long userId, String type, String title, String content, String link) {
        try {
            Notification notification = new Notification();
            notification.setUserId(userId);
            notification.setType(type);
            notification.setTitle(title);
            notification.setContent(content == null ? "" : content);
            notification.setLink(link);
            notification.setReadFlag(0);
            notification.setCreateTime(LocalDateTime.now());
            notificationMapper.insert(notification);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("id", notification.getId());
            payload.put("type", type);
            payload.put("title", title);
            payload.put("content", notification.getContent());
            payload.put("link", link);
            payload.put("unread", notificationMapper.countUnread(userId));
            payload.put("createTime", notification.getCreateTime());
            webSocketHandler.sendToUser(userId, "notification.created", payload);
        } catch (Exception e) {
            log.warn("通知写入/推送失败（不影响主业务）: userId={} type={} err={}",
                    userId, type, e.getMessage());
        }
    }

    public List<NotificationVO> list(long userId, int size) {
        int limit = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        List<Notification> rows = notificationMapper.selectList(
                new LambdaQueryWrapper<Notification>()
                        .eq(Notification::getUserId, userId)
                        .orderByDesc(Notification::getId)
                        .last("LIMIT " + limit));
        return rows.stream().map(this::toVO).toList();
    }

    public long unreadCount(long userId) {
        return notificationMapper.countUnread(userId);
    }

    /** 分页查询（通知中心）：type 精确过滤，unread=true/false 过滤读态 */
    public Page<NotificationVO> page(long userId, long page, long size, String type, Boolean unread) {
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        LambdaQueryWrapper<Notification> wrapper = new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(StringUtils.hasText(type), Notification::getType, type)
                .eq(Boolean.TRUE.equals(unread), Notification::getReadFlag, 0)
                .eq(Boolean.FALSE.equals(unread), Notification::getReadFlag, 1)
                .orderByDesc(Notification::getId);
        Page<Notification> result = notificationMapper.selectPage(
                Page.of(safePage, safeSize), wrapper);
        Page<NotificationVO> voPage = new Page<>(
                result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(result.getRecords().stream().map(this::toVO).toList());
        return voPage;
    }

    /** 幂等口径：同类型同链接已触达的接收人集合（批量取回，供定时提醒去重） */
    public Set<Long> receiversOf(String type, String link) {
        return new HashSet<>(notificationMapper.selectReceiverIdsByTypeAndLink(type, link));
    }

    /** 单条已读（仅本人通知，越权/不存在静默为 0 行） */
    public int markRead(long userId, long id) {
        return notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getId, id)
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0)
                .set(Notification::getReadFlag, 1));
    }

    public int markAllRead(long userId) {
        return notificationMapper.markAllRead(userId);
    }

    /** 清空已读：物理删除本人所有已读通知（未读保留），返回删除条数 */
    public int clearRead(long userId) {
        return notificationMapper.delete(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 1));
    }

    private NotificationVO toVO(Notification notification) {
        return new NotificationVO(notification.getId(), notification.getType(),
                notification.getTitle(), notification.getContent(), notification.getLink(),
                Integer.valueOf(1).equals(notification.getReadFlag()),
                notification.getCreateTime());
    }
}
