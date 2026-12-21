package com.aies.controller;

import com.aies.model.ReportOverviewDTO;
import com.aies.security.LoginPrincipal;
import com.aies.service.ReportCsvFormatter;
import com.aies.service.ReportExportService;
import com.aies.service.ReportQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 报表控制器 MockMvc 契约测试（@PreAuthorize负例归实弹，同 EvaluationControllerTest 口径）。 */
class ReportControllerTest {

    private MockMvc mockMvc;
    private ReportQueryService reportQueryService;

    @BeforeEach
    void setUp() {
        reportQueryService = Mockito.mock(ReportQueryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new ReportController(reportQueryService,
                Mockito.mock(ReportExportService.class), new ReportCsvFormatter())).build();
        LoginPrincipal principal = new LoginPrincipal(2L, "jti", "raw", "TEACHER",
                Long.MAX_VALUE);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    @Test
    @DisplayName("教师overview：200+四图JSON形状")
    void overviewReturnsDto() throws Exception {
        when(reportQueryService.overviewForTeacher(2L)).thenReturn(ReportOverviewDTO.empty());

        mockMvc.perform(get("/api/reports/overview").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.tasks").isArray())
                .andExpect(jsonPath("$.data.scoreDist.length()").value(5))
                .andExpect(jsonPath("$.data.scoreGapDist.length()").value(5));
    }

    @Test
    @DisplayName("学生overview/me：200（端点层无studentId参数——D-36确认点1）")
    void overviewMePassesPrincipalUserId() throws Exception {
        when(reportQueryService.overviewForMe(anyLong())).thenReturn(ReportOverviewDTO.empty());

        mockMvc.perform(get("/api/reports/overview/me").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
        verify(reportQueryService).overviewForMe(2L);
    }

    @Test
    @DisplayName("refresh：教师scope删键")
    void refreshDeletesTeacherScope() throws Exception {
        mockMvc.perform(post("/api/reports/refresh")).andExpect(status().isOk());
        verify(reportQueryService).refreshTeacher(2L);
    }

    @Test
    void defaultsToCsvAndRejectsUnknownFormats() throws Exception {
        when(reportQueryService.overviewForTeacher(2L)).thenReturn(ReportOverviewDTO.empty());
        var csv = mockMvc.perform(get("/api/reports/export")).andExpect(status().isOk())
                .andReturn().getResponse();
        org.assertj.core.api.Assertions.assertThat(csv.getContentAsString()).startsWith("\uFEFF任务统计");
        mockMvc.perform(get("/api/reports/export").param("format", "html"))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"csv", "xlsx", "pdf"})
    void studentExportUsesOnlyCurrentUser(String format) throws Exception {
        LoginPrincipal principal = new LoginPrincipal(5L, "jti", "raw", "STUDENT", Long.MAX_VALUE);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        when(reportQueryService.overviewForMe(5L)).thenReturn(ReportOverviewDTO.empty());
        var response = mockMvc.perform(get("/api/reports/export")
                        .param("studentId", "99").param("format", format))
                .andExpect(status().isOk()).andReturn().getResponse();
        org.assertj.core.api.Assertions.assertThat(response.getHeader("Content-Disposition")).endsWith("." + format);
        verify(reportQueryService).overviewForMe(5L);
        Mockito.verifyNoMoreInteractions(reportQueryService);
    }
}
