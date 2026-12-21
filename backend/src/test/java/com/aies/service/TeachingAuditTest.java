package com.aies.service;

import com.aies.dto.SubmissionVO;
import com.aies.entity.AuditLog;
import com.aies.entity.EvaluationResult;
import com.aies.entity.Submission;
import com.aies.mapper.AuditLogMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class TeachingAuditTest {
    @EnableTransactionManagement
    static class EnableTransactions {}

    static class Workflow {
        private final JdbcTemplate jdbc;

        Workflow(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @OperationLog(value = "SUBMIT_WORK", module = "submission", target = "task")
        @Transactional(rollbackFor = Exception.class)
        public SubmissionVO submit(long task, String content, LoginPrincipal actor) {
            jdbc.update("insert into work_items values (?)", task);
            if (task == 9) {
                throw new IllegalStateException(content);
            }
            var work = new SubmissionVO();
            work.setId(77L);
            return work;
        }

        @OperationLog(value = "AI_RESULT", module = "evaluation", target = "submission")
        public EvaluationResult ai(long submission, String status) {
            var result = new EvaluationResult();
            result.setId(87L);
            result.setStatus(status);
            result.setAiComment("private-comment");
            return result;
        }
    }

    @Test
    void commitAndRollbackProduceOneSanitizedOutcomeEach() {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            var source = new DriverManagerDataSource("jdbc:h2:mem:teachingAudit;DB_CLOSE_DELAY=-1");
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("create table work_items(id bigint)");
            var mapper = mock(AuditLogMapper.class);
            ctx.registerBean(JdbcTemplate.class, () -> jdbc);
            ctx.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(source));
            ctx.registerBean(AdminAuditService.class, () -> new AdminAuditService(mapper, new ObjectMapper()));
            ctx.register(EnableTransactions.class, OperationAuditConfig.class, Workflow.class);
            ctx.refresh();
            var service = ctx.getBean(Workflow.class);
            var actor = new LoginPrincipal(7L, "", "", "STUDENT", 0L);
            service.submit(8, "private-content", actor);
            assertThatThrownBy(() -> service.submit(9, "private-content", actor))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForList("select id from work_items", Long.class)).containsExactly(8L);
            var capture = ArgumentCaptor.forClass(AuditLog.class);
            verify(mapper, times(2)).insert(capture.capture());
            var rows = capture.getAllValues();
            assertThat(rows.get(0).getTarget()).isEqualTo("submission:77");
            assertThat(rows.get(0).getDetail()).contains("taskId", "SUCCESS").doesNotContain("private-content");
            assertThat(rows.get(1).getTarget()).isEqualTo("task:9");
            assertThat(rows.get(1).getDetail()).contains("FAILURE").doesNotContain("SUCCESS", "private-content");
        }
    }

    @Test
    void backgroundResultsAreNotStudentActions() {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            var mapper = mock(AuditLogMapper.class);
            ctx.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            var submissions = mock(SubmissionMapper.class);
            var work = new Submission();
            work.setStudentId(7L);
            work.setTaskId(8L);
            when(submissions.selectById(77L)).thenReturn(work);
            ctx.registerBean(SubmissionMapper.class, () -> submissions);
            ctx.registerBean(AdminAuditService.class, () -> new AdminAuditService(mapper, new ObjectMapper()));
            ctx.register(EnableTransactions.class, OperationAuditConfig.class, Workflow.class);
            ctx.refresh();
            var service = ctx.getBean(Workflow.class);
            service.ai(77, "AI_DONE");
            service.ai(77, "FAILED");
            var capture = ArgumentCaptor.forClass(AuditLog.class);
            verify(mapper, times(2)).insert(capture.capture());
            var rows = capture.getAllValues();
            assertThat(rows.get(0).getAction()).isEqualTo("AI_RESULT");
            assertThat(rows.get(1).getAction()).isEqualTo("AI_FAILED");
            assertThat(rows.get(1).getDetail()).contains("FAILURE", "SYSTEM_AI", "evaluationId")
                    .doesNotContain("private-comment");
        }
    }
}
