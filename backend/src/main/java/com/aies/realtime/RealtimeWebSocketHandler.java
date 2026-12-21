package com.aies.realtime;

import com.aies.entity.User;
import com.aies.mapper.UserMapper;
import com.aies.security.JwtService;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 评价状态实时通道（WebSocket）。
 *
 * <p>握手时用 query token 校验 JWT（浏览器 WebSocket 无法方便设置 Authorization 头），
 * 客户端每 10 秒发送 ping，节点通过 Redis Pub/Sub 转发聊天事件。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RealtimeWebSocketHandler extends TextWebSocketHandler {
    private static final String PING_TYPE = "ping";
    private static final String TYPE_FIELD = "type";

    private final JwtService jwtService;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redis;
    public static final String CHANNEL = "aies:chat:relay:v1";
    private static final long IDLE_MS = 35000L;
    private final String node = UUID.randomUUID().toString();

    private record Relay(String source, long user, String type, Object data) {
    }

    private final Map<Long, Set<WebSocketSession>> sessionsByUser = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String token = UriComponentsBuilder.fromUri(session.getUri())
                .build().getQueryParams().getFirst("token");
        try {
            LoginPrincipal principal = jwtService.parseAccessToken(token);
            if (jwtService.isAccessTokenBlacklisted(principal.jti())) {
                throw new IllegalArgumentException("token revoked");
            }
            User user = userMapper.selectById(principal.userId());
            if (user == null || user.getStatus() == null || user.getStatus() != 1) {
                throw new IllegalArgumentException("account disabled");
            }
            session.getAttributes().put("userId", principal.userId());
            session.getAttributes().put("expiry", principal.expiresAtMillis());
            session.getAttributes().put("jti", principal.jti());
            sessionsByUser.compute(principal.userId(), (id, current) -> {
                Set<WebSocketSession> set = current == null ? ConcurrentHashMap.newKeySet() : current;
                set.add(session);
                return set;
            });
            touch(session);
            send(session, Map.of("type", "connected", "userId", principal.userId()));
        } catch (Exception e) {
            log.debug("WebSocket 鉴权失败: {}", e.getMessage());
            session.close(CloseStatus.POLICY_VIOLATION.withReason("unauthorized"));
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        Map<String, Object> payload;
        try {
            payload = objectMapper.readValue(message.getPayload(), new TypeReference<>() {
            });
        } catch (Exception e) {
            // 非 JSON 控制帧忽略即可，不能让单帧解析失败把聊天连接关掉
            log.debug("WebSocket 控制帧解析失败，已忽略: {}", e.getMessage());
            return;
        }
        if (payload != null && PING_TYPE.equals(payload.get(TYPE_FIELD))) {
            var attrs = session.getAttributes();
            if (expired(session) || jwtService.isAccessTokenBlacklisted((String) attrs.get("jti"))) {
                session.close(CloseStatus.POLICY_VIOLATION.withReason("unauthorized"));
                return;
            }
            touch(session);
            send(session, Map.of("type", "pong", "ts", System.currentTimeMillis()));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        removeSession(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WebSocket 传输异常: {}", exception.getMessage());
        removeSession(session);
    }

    /** 用户是否有在线标签页（聊天会话列表在线状态） */
    public boolean isOnline(long userId) {
        Set<WebSocketSession> sessions = sessionsByUser.get(userId);
        if (sessions != null && !sessions.isEmpty()) {
            return true;
        }
        try {
            Long count = redis.opsForZSet().count(presence(userId), System.currentTimeMillis() + 1,
                    Double.POSITIVE_INFINITY);
            return count != null && count > 0;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private String presence(long user) {
        return "aies:chat:online:" + user;
    }

    private void touch(WebSocketSession session) {
        long now = System.currentTimeMillis();
        session.getAttributes().put("lastPing", now);
        String key = presence((Long) session.getAttributes().get("userId"));
        try {
            redis.opsForZSet().removeRangeByScore(key, 0, now);
            redis.opsForZSet().add(key, node + session.getId(), now + IDLE_MS);
            redis.expire(key, java.time.Duration.ofMinutes(1));
        } catch (RuntimeException ex) {
            log.debug("在线状态暂时使用本机记录");
        }
    }

    private boolean expired(WebSocketSession session) {
        return session.getAttributes().get("expiry") instanceof Long end && end <= System.currentTimeMillis();
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 10000L)
    public void reap() {
        sessionsByUser.values().forEach(set -> set.forEach(session -> {
            long last = (long) session.getAttributes().getOrDefault("lastPing", System.currentTimeMillis());
            if (expired(session) || System.currentTimeMillis() - last > IDLE_MS) {
                try {
                    session.close(expired(session) ? CloseStatus.POLICY_VIOLATION : CloseStatus.GOING_AWAY);
                } catch (java.io.IOException ex) {
                    log.debug("连接已关闭");
                } finally {
                    removeSession(session);
                }
            }
        }));
    }

    /** 向用户的所有在线标签页推送事件 */
    public void sendToUser(long userId, String type, Object data) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch(userId, type, data);
                }
            });
        } else {
            dispatch(userId, type, data);
        }
    }

    private void dispatch(long userId, String type, Object data) {
        local(userId, type, data);
        if (type.startsWith("chat.") || "notification.created".equals(type)) {
            try {
                redis.convertAndSend(CHANNEL, objectMapper.writeValueAsString(new Relay(node, userId, type, data)));
            } catch (Exception ex) {
                log.warn("实时转发失败，聊天记录可从历史补收 userId={}", userId);
            }
        }
    }

    public void receive(byte[] bytes) {
        try {
            Relay relay = objectMapper.readValue(bytes, Relay.class);
            if (!node.equals(relay.source())) {
                local(relay.user(), relay.type(), relay.data());
            }
        } catch (Exception ex) {
            log.warn("忽略无效实时事件");
        }
    }

    private void local(long userId, String type, Object data) {
        Set<WebSocketSession> sessions = sessionsByUser.get(userId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        Map<String, Object> payload = Map.of(
                "type", type,
                "data", data,
                "ts", System.currentTimeMillis());
        sessions.forEach(session -> send(session, payload));
    }

    private void send(WebSocketSession session, Object payload) {
        if (expired(session)) {
            return;
        }
        if (!session.isOpen()) {
            removeSession(session);
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(payload);
            synchronized (session) {
                session.sendMessage(new TextMessage(json));
            }
        } catch (Exception e) {
            log.debug("WebSocket 推送失败，移除会话: {}", e.getMessage());
            removeSession(session);
        }
    }

    private void removeSession(WebSocketSession session) {
        Object userId = session.getAttributes().get("userId");
        if (userId instanceof Long id) {
            sessionsByUser.computeIfPresent(id, (key, set) -> {
                set.remove(session);
                return set.isEmpty() ? null : set;
            });
            try {
                redis.opsForZSet().remove(presence(id), node + session.getId());
            } catch (RuntimeException ex) {
                log.debug("在线记录等待自然过期");
            }
        }
    }
}
