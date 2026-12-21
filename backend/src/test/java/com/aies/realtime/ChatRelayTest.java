package com.aies.realtime;

import com.aies.entity.User;
import com.aies.mapper.UserMapper;
import com.aies.security.JwtService;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatRelayTest {
    @Test
    void relayOnlyAfterCommitAndNoEcho() throws Exception {
        var jwt = mock(JwtService.class);
        var users = mock(UserMapper.class);
        var redis = mock(StringRedisTemplate.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        var first = new RealtimeWebSocketHandler(jwt, users, new ObjectMapper(), redis);
        var second = new RealtimeWebSocketHandler(jwt, users, new ObjectMapper(), redis);
        var user = new User();
        user.setStatus(1);
        when(users.selectById(7L)).thenReturn(user);
        when(jwt.parseAccessToken("sample")).thenReturn(new LoginPrincipal(7, "id", "", "STUDENT", Long.MAX_VALUE));
        var a = socket();
        var b = socket();
        first.afterConnectionEstablished(a);
        second.afterConnectionEstablished(b);
        doAnswer(invocation -> {
            byte[] data = invocation.getArgument(1, String.class).getBytes(StandardCharsets.UTF_8);
            first.receive(data);
            second.receive(data);
            return 2L;
        }).when(redis).convertAndSend(eq(RealtimeWebSocketHandler.CHANNEL), anyString());
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            first.sendToUser(7, "chat.group.message", Map.of("id", 5));
            verify(redis, never()).convertAndSend(anyString(), any());
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCommit());
            verify(a).sendMessage(argThat(m -> m.getPayload().toString().contains("chat.group.message")));
            verify(b).sendMessage(argThat(m -> m.getPayload().toString().contains("chat.group.message")));
        } finally {
            TransactionSynchronizationManager.clear();
        }
        second.handleTextMessage(b, new TextMessage("{\"type\":\"ping\"}"));
        verify(b).sendMessage(argThat(m -> m.getPayload().toString().contains("pong")));
        b.getAttributes().put("lastPing", 1L);
        second.reap();
        verify(b).close(CloseStatus.GOING_AWAY);
        a.getAttributes().put("expiry", 1L);
        first.reap();
        verify(a).close(CloseStatus.POLICY_VIOLATION);
    }

    private WebSocketSession socket() {
        var session = mock(WebSocketSession.class);
        when(session.getUri()).thenReturn(URI.create("ws://localhost/ws?token=sample"));
        when(session.getAttributes()).thenReturn(new HashMap<>());
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
