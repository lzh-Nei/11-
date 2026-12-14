package com.aies.service;

import com.aies.dto.admin.AdminDtos.MqMonitorVO;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 管理端 MQ 监控面板的告警口径：broker 断开、近期评价失败都必须体现为告警。
 * 迁移到 Kafka 后，队列深度改由 KafkaQueueMetrics 的 consumer lag 快照提供。
 */
class MqMonitorServiceTest {

    private KafkaQueueMetrics queueMetrics;
    private EvaluationResultMapper evaluationResultMapper;
    private MqMonitorService service;

    @BeforeEach
    void setUp() {
        queueMetrics = mock(KafkaQueueMetrics.class);
        evaluationResultMapper = mock(EvaluationResultMapper.class);
        MqMonitorService monitor = new MqMonitorService(queueMetrics, mock(SubmissionMapper.class),
                evaluationResultMapper, mock(TaskMapper.class), mock(UserMapper.class),
                new MqAlertMonitor(queueMetrics, 1, 100));
        ReflectionTestUtils.setField(monitor, "bootstrapServers", "localhost:9092");
        service = monitor;
    }

    private void topicsHealthy() {
        when(queueMetrics.snapshot(anyString(), anyString(), anyBoolean()))
                .thenReturn(new KafkaQueueMetrics.Snapshot(true, 0, 1, null));
    }

    @Test
    void statusRaisesErrorWhenBrokerUnreachable() {
        when(queueMetrics.snapshot(anyString(), anyString(), anyBoolean()))
                .thenReturn(new KafkaQueueMetrics.Snapshot(false, null, null, "无法连接 Kafka broker"));
        when(evaluationResultMapper.selectCount(any())).thenReturn(0L);

        MqMonitorVO vo = service.status();

        assertThat(vo.brokerConnected()).isFalse();
        assertThat(vo.alert().alert()).isTrue();
        assertThat(vo.alert().level()).isEqualTo("ERROR");
        assertThat(vo.alert().messages()).anyMatch(m -> m.contains("无法连接消息队列服务"));
    }

    @Test
    void statusWarnsWhenRecentEvaluationsFailed() {
        topicsHealthy();
        // 主题水位全 0（无积压、无死信），但近 30 分钟有 2 条评价失败
        when(evaluationResultMapper.selectCount(any())).thenReturn(2L);

        MqMonitorVO vo = service.status();

        assertThat(vo.brokerConnected()).isTrue();
        assertThat(vo.alert().alert()).isTrue();
        assertThat(vo.alert().level()).isEqualTo("WARN");
        assertThat(vo.alert().messages()).anyMatch(m -> m.contains("近30分钟评价失败 2 条"));
    }

    @Test
    void statusQuietWhenTopicAndEvaluationsHealthy() {
        topicsHealthy();
        when(evaluationResultMapper.selectCount(any())).thenReturn(0L);

        MqMonitorVO vo = service.status();

        assertThat(vo.alert().alert()).isFalse();
        assertThat(vo.alert().level()).isEqualTo("OK");
        assertThat(vo.alert().messages()).isEmpty();
    }
}
