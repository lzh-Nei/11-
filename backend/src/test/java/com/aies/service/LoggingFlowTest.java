package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.config.TracePropagation;
import com.aies.entity.AuditLog;
import com.aies.mapper.AuditLogMapper;
import com.aies.security.LoginPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class LoggingFlowTest {
    private final LoginPrincipal admin = new LoginPrincipal(1L, "test", "", "ADMIN", 0L);

    @Test
    void actualLogbackPatternMasksMessageAndStackWithoutDuplicate() throws Exception {
        String xml = Files.readString(Path.of("src/main/resources/logback-spring.xml"));
        String pattern = xml.split("LOG_PATTERN\"\\s+value=\"")[1].split("\"")[0];
        var layout = new ch.qos.logback.classic.PatternLayout();
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger("test.masked");
        layout.setContext(logger.getLoggerContext());
        layout.getInstanceConverterMap().put("masked", com.aies.log.SafeLogConverter.class.getName());
        layout.setPattern(pattern);
        layout.start();
        var event = new ch.qos.logback.classic.spi.LoggingEvent("test", logger,
                ch.qos.logback.classic.Level.ERROR, "{\"password\":\"private data\"}",
                new IllegalStateException("token=sensitive"), null);
        event.setMDCPropertyMap(Map.of("traceId", "req-007"));
        String result = layout.doLayout(event);
        assertThat(result).contains("[req-007]", "***").containsOnlyOnce("IllegalStateException")
                .doesNotContain("sensitive", "private data", "PARSER_ERROR");
    }

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @EnableTransactionManagement
    static class EnableProxies {
    }

    static class Demo {
        private final AdminAuditService audit;

        Demo(AdminAuditService audit) {
            this.audit = audit;
        }

        @OperationLog("SAVE")
        public void save(LoginPrincipal principal, boolean manual) {
            if (manual) {
                audit.record(principal, "system", "SAVE", "original", Map.of("before", 1));
            }
        }

        @OperationLog("FAIL")
        public void fail(LoginPrincipal principal) {
            throw new IllegalArgumentException("private details");
        }
    }

    @Test
    void springAdvisorRecordsManualAndAutomaticOnceAndRethrows() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var mapper = mock(AuditLogMapper.class);
            context.registerBean(AdminAuditService.class, () -> new AdminAuditService(mapper, new ObjectMapper()));
            context.register(EnableProxies.class, OperationAuditConfig.class, Demo.class);
            context.refresh();
            Demo demo = context.getBean(Demo.class);
            MDC.put("traceId", "abc");
            demo.save(admin, true);
            demo.save(admin, false);
            assertThatThrownBy(() -> demo.fail(admin)).isInstanceOf(IllegalArgumentException.class);
            var capture = ArgumentCaptor.forClass(AuditLog.class);
            verify(mapper, times(3)).insert(capture.capture());
            var logs = capture.getAllValues();
            assertThat(logs.get(0).getDetail()).contains("before", "traceId", "abc", "elapsedMs", "SUCCESS");
            assertThat(logs.get(1).getDetail()).contains("SUCCESS", "save");
            assertThat(logs.get(2).getDetail()).contains("FAILURE", "IllegalArgumentException")
                    .doesNotContain("private details");
        }
    }

    @Test
    void archiveFindsExactTraceAcrossBothApps(@TempDir Path root) throws Exception {
        Path first = Files.createDirectory(root.resolve("logs"));
        Path second = Files.createDirectory(root.resolve("logs-app2"));
        var service = new LogArchiveService(first.toString());
        var day = LocalDate.parse("2026-12-01");
        String head = day + " 10:00:12.000 ERROR [thread] ";
        Files.writeString(first.resolve("aies.2026-12-01.0.log"),
                head + "[abc] app - token=private\n    at Test.java:2\n" + head + "[abcd] ignored");
        Files.writeString(second.resolve("aies.log"), head + "[abc] app - 慢请求: /api/test");
        var page = service.search(admin, day, "abc", "", "");
        assertThat(page.errors()).isEqualTo(2);
        assertThat(page.slow()).isOne();
        assertThat(page.rows().toString()).contains("app2", "Test.java:2").doesNotContain("private", "ignored");
        assertThat(service.search(admin, day, "abc", "ERROR", "test.java").rows()).hasSize(1);
        assertThatThrownBy(() -> service.search(null, day, "", "", "")).isInstanceOf(BusinessException.class);
    }

    @Test
    void executorAndKafkaCarryTraceWithoutLeakingIt() {
        MDC.put("traceId", "first");
        var task = TracePropagation.wrap(() -> assertThat(MDC.get("traceId")).isEqualTo("first"));
        var sent = new TracePropagation.Sender().onSend(
                new org.apache.kafka.clients.producer.ProducerRecord<>("events", "data"));
        MDC.put("traceId", "second");
        task.run();
        assertThat(MDC.get("traceId")).isEqualTo("second");
        var consumer = new TracePropagation().traceConsumer();
        var record = new org.apache.kafka.clients.consumer.ConsumerRecord<Object, Object>("events", 0, 1L, 1, 1);
        record.headers().add(sent.headers().lastHeader("X-Request-Id"));
        consumer.intercept(record, null);
        assertThat(MDC.get("traceId")).isEqualTo("first");
        consumer.afterRecord(record, null);
        assertThat(MDC.get("traceId")).isNull();
    }
}
