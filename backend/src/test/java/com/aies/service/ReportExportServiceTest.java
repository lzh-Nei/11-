package com.aies.service;

import com.aies.entity.ReportExportTask;
import com.aies.mapper.ReportExportTaskMapper;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ReportExportServiceTest {

    @ParameterizedTest
    @CsvSource({"TEACHER,teacher", "STUDENT,me"})
    void queuedExportPreservesRoleScope(String role, String scope) throws Exception {
        var mapper = mock(ReportExportTaskMapper.class);
        var json = new ObjectMapper();
        var service = new ReportExportService(mapper, mock(ReportQueryService.class),
                new ReportCsvFormatter(), mock(FileStorage.class), json);
        service.create(new LoginPrincipal(42L, "jti", "raw", role, Long.MAX_VALUE));

        var task = ArgumentCaptor.forClass(ReportExportTask.class);
        verify(mapper).insert(task.capture());
        assertThat(task.getValue().getRequesterId()).isEqualTo(42L);
        assertThat(json.readTree(task.getValue().getFilterJson()).path("scope").asText()).isEqualTo(scope);
    }
}
