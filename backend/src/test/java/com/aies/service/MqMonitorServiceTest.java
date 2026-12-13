package com.aies.service;

import com.aies.config.RabbitConfig;
import com.aies.dto.admin.AdminDtos.MqMonitorVO;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 管理端 MQ 监控面板的告警口径：broker 断开、近期评价失败都必须体现为告警。
 */
class MqMonitorServiceTest {

    private RabbitAdmin admin;
    private EvaluationResultMapper evaluationResultMapper;
    private MqMonitorService service;

    @BeforeEach
    void setUp() {
        admin = mock(RabbitAdmin.class);
        evaluationResultMapper = mock(EvaluationResultMapper.class);
        MqMonitorService monitor = new MqMonitorService(admin, mock(SubmissionMapper.class),
                evaluationResultMapper, mock(TaskMapper.class), mock(UserMapper.class),
                new MqAlertMonitor(admin, 1, 100));
        ReflectionTestUtils.setField(monitor, "rabbitHost", "rabbitmq");
        ReflectionTestUtils.setField(monitor, "rabbitPort", 5672);
        service = monitor;
    }

    private void queuesHealthy() {
        when(admin.getQueueInfo(anyString()))
                .thenAnswer(invocation -> new QueueInformation(
                        invocation.getArgument(0, String.class), 0, 1));
    }

    @Test
    void statusRaisesErrorWhenBrokerUnreachable() {
        when(admin.getQueueInfo(anyString())).thenThrow(new AmqpException("broker down"));
        when(evaluationResultMapper.selectCount(any())).thenReturn(0L);

        MqMonitorVO vo = service.status();

        assertThat(vo.rabbitConnected()).isFalse();
        assertThat(vo.alert().alert()).isTrue();
        assertThat(vo.alert().level()).isEqualTo("ERROR");
        assertThat(vo.alert().messages()).anyMatch(m -> m.contains("无法连接消息队列服务"));
    }

    @Test
    void statusWarnsWhenRecentEvaluationsFailed() {
        queuesHealthy();
        // 队列水位全 0（无积压、无死信），但近 30 分钟有 2 条评价失败
        when(evaluationResultMapper.selectCount(any())).thenReturn(2L);

        MqMonitorVO vo = service.status();

        assertThat(vo.rabbitConnected()).isTrue();
        assertThat(vo.alert().alert()).isTrue();
        assertThat(vo.alert().level()).isEqualTo("WARN");
        assertThat(vo.alert().messages()).anyMatch(m -> m.contains("近30分钟评价失败 2 条"));
    }

    @Test
    void statusQuietWhenQueueAndEvaluationsHealthy() {
        queuesHealthy();
        when(evaluationResultMapper.selectCount(any())).thenReturn(0L);

        MqMonitorVO vo = service.status();

        assertThat(vo.alert().alert()).isFalse();
        assertThat(vo.alert().level()).isEqualTo("OK");
        assertThat(vo.alert().messages()).isEmpty();
    }
}
