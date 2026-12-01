package com.aies.service;

import com.aies.entity.AuditLog;
import com.aies.mapper.AuditLogMapper;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 审计写入：明细脱敏落库、写库异常降级不反噬业务。 */
class AdminAuditServiceTest {

    private final AuditLogMapper mapper = mock(AuditLogMapper.class);
    private final AdminAuditService service = new AdminAuditService(mapper, new ObjectMapper());

    private LoginPrincipal admin() {
        return new LoginPrincipal(1L, "jti", "raw", "ADMIN", Long.MAX_VALUE);
    }

    @Test
    void sanitizesDetailBeforeInsert() {
        service.record(admin(), "user", "UPDATE_USER", "user:2",
                Map.of("phone", "13812345678", "email", "zhangsan@example.com"));

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getDetail())
                .contains("138****5678")
                .contains("zh***@example.com")
                .doesNotContain("13812345678")
                .doesNotContain("zhangsan@example.com");
    }

    @Test
    void degradesWhenInsertFails() {
        when(mapper.insert(any(AuditLog.class))).thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> service.record(admin(), "user", "ADD_USER", "user:3", Map.of()))
                .doesNotThrowAnyException();
    }
}
