package com.aies.controller;

import com.aies.exception.ApiExceptionHandler;
import com.aies.security.LoginPrincipal;
import com.aies.service.ChatService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ChatController 单测（聊天记录分页参数契约：默认条数 30、上限 50 的中文提示、
 * 缺少 peerId 时指明字段名）。方法级 @Min/@Max 由 Bean Validation 直接校验参数。
 */
class ChatControllerTest {

    private ChatService chatService;
    private ChatController controller;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        chatService = mock(ChatService.class);
        controller = new ChatController(chatService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void login() {
        LoginPrincipal principal = new LoginPrincipal(2L, "jti", "raw", "STUDENT", Long.MAX_VALUE);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "N/A"));
    }

    /** 方法级参数校验：返回被触发的提示文案集合 */
    private Set<String> validateMessages(long peerId, Long beforeId, int size) throws Exception {
        Method method = ChatController.class.getMethod(
                "messages", long.class, Long.class, int.class);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        Set<ConstraintViolation<ChatController>> violations = validator.forExecutables()
                .validateParameters(controller, method, new Object[]{peerId, beforeId, size});
        return violations.stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
    }

    /** 例1 不传 size 时按默认 30 条透传给 service */
    @Test
    void messagesUsesDefaultSize30() throws Exception {
        login();
        when(chatService.messages(any(), eq(2L), isNull(), eq(30))).thenReturn(List.of());

        mockMvc.perform(get("/api/chat/messages").param("peerId", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(0));

        verify(chatService).messages(any(LoginPrincipal.class), eq(2L), isNull(), eq(30));
    }

    /** 例2 显式传 size=50（上限边界）可正常通过 */
    @Test
    void messagesAcceptsSizeAtLimit() throws Exception {
        login();
        when(chatService.messages(any(), eq(2L), eq(100L), eq(50))).thenReturn(List.of());

        mockMvc.perform(get("/api/chat/messages")
                        .param("peerId", "2").param("beforeId", "100").param("size", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    /** 例3 缺少 peerId → 400/30000 且提示缺哪个参数 */
    @Test
    void messagesWithoutPeerIdNamesTheMissingParameter() throws Exception {
        login();

        mockMvc.perform(get("/api/chat/messages").param("size", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30000))
                .andExpect(jsonPath("$.message").value("缺少必填参数：peerId"));
    }

    /** 例4 size 超上限 → 中文提示（不再返回英文 must be less than or equal to 50） */
    @Test
    void messagesSizeOverLimitHasChineseMessage() throws Exception {
        assertThat(validateMessages(2L, null, 51)).contains("每页条数不能超过50");
    }

    /** 例5 size 低于下限 → 中文提示 */
    @Test
    void messagesSizeUnderLimitHasChineseMessage() throws Exception {
        assertThat(validateMessages(2L, null, 0)).contains("每页条数不能小于1");
    }

    /** 例6 边界值 1 与 50 均不产生校验违规 */
    @Test
    void messagesSizeBoundariesAreValid() throws Exception {
        assertThat(validateMessages(2L, null, 1)).isEmpty();
        assertThat(validateMessages(2L, null, 50)).isEmpty();
    }
}
