package com.aies.service;

import com.aies.config.KafkaTopicConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * MQ 积压告警巡检：定时读取主主题与死信主题水位（Kafka consumer lag）。
 *
 * <p>死信达到阈值或主主题积压超过阈值时输出 WARN；告警内容变化才重复输出，
 * 恢复后输出一次 INFO，避免每轮巡检刷屏。Kafka 不可用时降级为一条读取失败告警，
 * 不影响业务线程。管理端监控页也会基于同一批水位展示页面告警。</p>
 */
@Slf4j
@Service
public class MqAlertMonitor {

    private final KafkaQueueMetrics queueMetrics;
    private final long dlqWarnThreshold;
    private final long backlogWarnThreshold;
    private final AtomicReference<String> lastAlert = new AtomicReference<>("");

    public MqAlertMonitor(KafkaQueueMetrics queueMetrics,
                          @Value("${mq.alert.dlq-warn-threshold:1}") long dlqWarnThreshold,
                          @Value("${mq.alert.backlog-warn-threshold:100}") long backlogWarnThreshold) {
        this.queueMetrics = queueMetrics;
        this.dlqWarnThreshold = dlqWarnThreshold;
        this.backlogWarnThreshold = backlogWarnThreshold;
    }

    @Scheduled(fixedDelayString = "${mq.alert.check-ms:300000}",
            initialDelayString = "${mq.alert.initial-ms:60000}")
    public void check() {
        AlertState state = evaluate(); // 读取四个队列水位并计算告警状态
        String previous = lastAlert.getAndSet(state.signature()); // 记下上次告警签名
        if (state.signature().isEmpty()) { // 当前正常
            if (!previous.isEmpty()) { // 之前在告警、现在恢复了，打一条 INFO
                log.info("MQ队列告警已恢复: {}", previous);
            }
            return;
        }
        // 告警内容和上次不同才打日志，避免同一告警每轮重复刷屏
        if (!state.signature().equals(previous)) {
            log.warn("MQ队列告警: {}", String.join("；", state.messages()));
        }
    }

    /** 读取 broker 水位并计算告警；broker 不可用时降级为一条 ERROR 告警 */
    public AlertState evaluate() {
        try {
            return evaluate(pending(KafkaTopicConfig.PARSE_TOPIC, KafkaTopicConfig.PARSE_GROUP, false),
                    pending(KafkaTopicConfig.EVAL_TOPIC, KafkaTopicConfig.EVAL_GROUP, false),
                    pending(KafkaTopicConfig.PARSE_DLT_TOPIC, KafkaTopicConfig.PARSE_GROUP, true),
                    pending(KafkaTopicConfig.EVAL_DLT_TOPIC, KafkaTopicConfig.EVAL_GROUP, true));
        } catch (RuntimeException e) {
            List<String> messages = List.of("队列水位读取失败: " + e.getMessage());
            return new AlertState(true, "ERROR", String.join("|", messages), messages);
        }
    }

    /** broker 完全不可达时的告警快照（监控页复用，避免把断开误报成 OK） */
    public AlertState brokerDown() {
        List<String> messages = List.of("无法连接消息队列服务");
        return new AlertState(true, "ERROR", String.join("|", messages), messages);
    }

    /** 基于已获取的主题水位计算告警（管理端快照复用，避免重复查询 broker） */
    public AlertState evaluate(long parseReady, long evalReady, long parseDlq, long evalDlq) {
        List<String> messages = new ArrayList<>();
        boolean deadLetter = false;
        if (parseReady > backlogWarnThreshold) {
            messages.add("解析队列积压 " + parseReady + " 条");
        }
        if (evalReady > backlogWarnThreshold) {
            messages.add("评价队列积压 " + evalReady + " 条");
        }
        if (parseDlq >= dlqWarnThreshold) {
            messages.add("解析死信 " + parseDlq + " 条");
            deadLetter = true;
        }
        if (evalDlq >= dlqWarnThreshold) {
            messages.add("评价死信 " + evalDlq + " 条");
            deadLetter = true;
        }
        String level = messages.isEmpty() ? "OK" : (deadLetter ? "ERROR" : "WARN");
        return new AlertState(!messages.isEmpty(), level, String.join("|", messages),
                List.copyOf(messages));
    }

    /** broker 不可用即视为读取失败，交给上层降级成一条告警 */
    private long pending(String topic, String groupId, boolean deadLetter) {
        KafkaQueueMetrics.Snapshot snapshot = queueMetrics.snapshot(topic, groupId, deadLetter);
        if (!snapshot.available()) {
            String reason = snapshot.error() == null ? "broker 不可用" : snapshot.error();
            throw new IllegalStateException(reason);
        }
        return snapshot.pending() == null ? 0L : snapshot.pending().longValue();
    }

    /**
     * 告警快照：signature 用于状态变化去重
     *
     * @param alert 告警内容
     * @param level 级别
     * @param signature 签名
     * @param messages 消息列表
     */
    public record AlertState(boolean alert, String level, String signature, List<String> messages) {
    }
}
