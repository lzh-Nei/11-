package com.aies.service;

import com.aies.config.KafkaTopicConfig;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** MQ 积压/死信告警阈值计算（Kafka consumer lag 口径）。 */
class MqAlertMonitorTest {
    @Test
    void limitsRecoveryDuringBacklog() {
        var monitor = new MqAlertMonitor(metricsWith(101, 0, 0, 0), 1, 100);
        assertThat(monitor.recoveryLimit(50)).isEqualTo(50);
        monitor.evaluate();
        assertThat(monitor.recoveryLimit(50)).isEqualTo(10);
    }

    @Test
    void evaluateReportsBacklogAndDeadLetters() {
        KafkaQueueMetrics metrics = metricsWith(150, 0, 2, 0);
        MqAlertMonitor.AlertState state = new MqAlertMonitor(metrics, 1, 100).evaluate();

        assertThat(state.alert()).isTrue();
        assertThat(state.level()).isEqualTo("ERROR");
        assertThat(state.messages()).anyMatch(m -> m.contains("解析队列积压 150"));
        assertThat(state.messages()).anyMatch(m -> m.contains("解析死信 2"));
    }

    @Test
    void evaluateQuietWhenBelowThresholds() {
        KafkaQueueMetrics metrics = metricsWith(50, 0, 0, 0);
        MqAlertMonitor.AlertState state = new MqAlertMonitor(metrics, 1, 100).evaluate();

        assertThat(state.alert()).isFalse();
        assertThat(state.level()).isEqualTo("OK");
        assertThat(state.messages()).isEmpty();
        assertThat(state.signature()).isEmpty();
    }

    @Test
    void evaluateDegradesWhenBrokerUnavailable() {
        KafkaQueueMetrics metrics = mock(KafkaQueueMetrics.class);
        when(metrics.snapshot(anyString(), anyString(), anyBoolean()))
                .thenThrow(new KafkaException("broker down"));

        MqAlertMonitor.AlertState state = new MqAlertMonitor(metrics, 1, 100).evaluate();

        assertThat(state.alert()).isTrue();
        assertThat(state.level()).isEqualTo("ERROR");
        assertThat(state.messages().get(0)).contains("读取失败").contains("broker down");
    }

    @Test
    void eventAndFeatureBacklogAreVisible() {
        var monitor = new MqAlertMonitor(metricsWith(0, 0, 0, 0), 1, 100);
        var core = monitor.evaluate(0, 0, 0, 0);
        assertThat(monitor.extra(core, 101, 102, 0, 0).messages()).hasSize(2);
        assertThat(monitor.extra(core, 0, 0, 1, 2).level()).isEqualTo("ERROR");
    }

    private KafkaQueueMetrics metricsWith(int parse, int eval, int parseDlt, int evalDlt) {
        KafkaQueueMetrics metrics = mock(KafkaQueueMetrics.class);
        when(metrics.snapshot(anyString(), anyString(), anyBoolean()))
                .thenReturn(new KafkaQueueMetrics.Snapshot(true, 0, 1, null));
        when(metrics.snapshot(eq(KafkaTopicConfig.PARSE_TOPIC), anyString(), eq(false)))
                .thenReturn(new KafkaQueueMetrics.Snapshot(true, parse, 2, null));
        when(metrics.snapshot(eq(KafkaTopicConfig.EVAL_TOPIC), anyString(), eq(false)))
                .thenReturn(new KafkaQueueMetrics.Snapshot(true, eval, 1, null));
        when(metrics.snapshot(eq(KafkaTopicConfig.PARSE_DLT_TOPIC), anyString(), eq(true)))
                .thenReturn(new KafkaQueueMetrics.Snapshot(true, parseDlt, 0, null));
        when(metrics.snapshot(eq(KafkaTopicConfig.EVAL_DLT_TOPIC), anyString(), eq(true)))
                .thenReturn(new KafkaQueueMetrics.Snapshot(true, evalDlt, 0, null));
        return metrics;
    }
}
