package com.aies.controller;

import com.aies.dto.admin.AdminDtos.AuditLogFilter;
import com.aies.service.AdminSystemService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 审计日志查询仍接受原有扁平查询参数。 */
class AdminAuditControllerTest {

    @Test
    void bindsFilterWithIsoDatesAndDefaultPage() throws Exception {
        var system = mock(AdminSystemService.class);
        var controller = new AdminController(null, null, null, null, system, null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(get("/api/admin/audit-logs")
                .param("module", "user").param("action", "UPDATE_USER")
                .param("keyword", "test").param("operator", "teacher")
                .param("start", "2026-12-01T09:00:00").param("end", "2026-12-02T10:00:00")
                .param("sortBy", "id").param("sortOrder", "asc"))
                .andExpect(status().isOk());
        verify(system).auditLogs(1L, 20L, new AuditLogFilter("user", "UPDATE_USER", "test", "teacher",
                LocalDateTime.of(2026, 12, 1, 9, 0), LocalDateTime.of(2026, 12, 2, 10, 0)), "id", "asc");
    }
}
