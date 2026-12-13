package com.aies.controller;

import com.aies.dto.NotificationVO;
import com.aies.exception.ApiExceptionHandler;
import com.aies.security.LoginPrincipal;
import com.aies.service.NotificationService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * NotificationController 单测（通知中心分页参数契约：默认 30 条、上限 100、
 * 页码下限 1 的中文提示，以及未读数接口形状）。
 */
class NotificationControllerTest {

    private NotificationService notificationService;
    private NotificationController controller;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        notificationService = mock(NotificationService.class);
        controller = new NotificationController(notificationService);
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

    /** 例1 铃铛列表不传 size 时按默认 30 条查询 */
    @Test
    void listUsesDefaultSize30() throws Exception {
        login();
        when(notificationService.list(eq(2L), eq(30))).thenReturn(List.of());

        mockMvc.perform(get("/api/notifications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(0));

        verify(notificationService).list(2L, 30);
    }

    /** 例2 通知中心分页：筛选参数原样透传 */
    @Test
    void pagePassesFiltersThrough() throws Exception {
        login();
        Page<NotificationVO> page = new Page<>(2, 20);
        page.setRecords(List.of());
        page.setTotal(0);
        when(notificationService.page(eq(2L), eq(2L), eq(20L), eq("TASK"), eq(true)))
                .thenReturn(page);

        mockMvc.perform(get("/api/notifications/page")
                        .param("page", "2").param("size", "20")
                        .param("type", "TASK").param("unread", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(0));

        verify(notificationService).page(2L, 2L, 20L, "TASK", true);
    }

    /** 例3 未读数接口返回 {unread: n} */
    @Test
    void unreadCountReturnsNumber() throws Exception {
        login();
        when(notificationService.unreadCount(2L)).thenReturn(3L);

        mockMvc.perform(get("/api/notifications/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unread").value(3));
    }

    /** 例4 列表 size 超上限 → 中文提示 */
    @Test
    void listSizeOverLimitHasChineseMessage() throws Exception {
        Method method = NotificationController.class.getMethod("list", int.class);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        Set<ConstraintViolation<NotificationController>> violations = validator.forExecutables()
                .validateParameters(controller, method, new Object[]{101});

        assertThat(violations.stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet()))
                .contains("每页条数不能超过100");
    }

    /** 例5 分页 page=0 → 中文提示页码下限 */
    @Test
    void pageNumberBelowOneHasChineseMessage() throws Exception {
        Method method = NotificationController.class.getMethod(
                "page", long.class, int.class, String.class, Boolean.class);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        Set<ConstraintViolation<NotificationController>> violations = validator.forExecutables()
                .validateParameters(controller, method, new Object[]{0L, 20, null, null});

        assertThat(violations.stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet()))
                .contains("页码不能小于1");
    }

    /** 例6 分页 size=0 与 size=101 均被拒绝，边界值 1/100 合法 */
    @Test
    void pageSizeBoundariesBehave() throws Exception {
        Method method = NotificationController.class.getMethod(
                "page", long.class, int.class, String.class, Boolean.class);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

        Set<String> low = validator.forExecutables()
                .validateParameters(controller, method, new Object[]{1L, 0, null, null})
                .stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
        Set<String> high = validator.forExecutables()
                .validateParameters(controller, method, new Object[]{1L, 101, null, null})
                .stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
        Set<String> atLimit = validator.forExecutables()
                .validateParameters(controller, method, new Object[]{1L, 100, null, null})
                .stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());

        assertThat(low).contains("每页条数不能小于1");
        assertThat(high).contains("每页条数不能超过100");
        assertThat(atLimit).isEmpty();
    }
}