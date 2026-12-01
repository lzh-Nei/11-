package com.aies.service;

import com.aies.mapper.AuditLogMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 审计保留期清理：关闭开关不删除、正常删除、底层异常降级不抛出。 */
class AuditRetentionServiceTest {

    private final AuditLogMapper mapper = mock(AuditLogMapper.class);

    private AuditRetentionService service(int retentionDays) {
        AuditRetentionService service = new AuditRetentionService(mapper);
        ReflectionTestUtils.setField(service, "retentionDays", retentionDays);
        return service;
    }

    @Test
    void skipsWhenRetentionDisabled() {
        service(0).purgeExpired();

        verify(mapper, never()).delete(any(Wrapper.class));
    }

    @Test
    void deletesRowsOlderThanRetention() {
        when(mapper.delete(any(Wrapper.class))).thenReturn(12);

        service(180).purgeExpired();

        verify(mapper).delete(any(Wrapper.class));
    }

    @Test
    void swallowsMapperFailure() {
        when(mapper.delete(any(Wrapper.class))).thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> service(180).purgeExpired()).doesNotThrowAnyException();
    }
}
