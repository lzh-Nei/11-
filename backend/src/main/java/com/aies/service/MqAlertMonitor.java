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

    @Value("${aies.kafka.topic:aies.submission.events}")
    private String eventTopic = "aies.submission.events";
    @Value("${spring.kafka.consumer.group-id:aies-event-group}")
    private String eventGroup = KafkaTopicConfig.EVENT_GROUP;
    private final KafkaQueueMetrics queueMetrics;
    private final long dlqWarnThreshold;
    private final long backlogWarnThreshold;
    private volatile boolean backlogged;

    public int recoveryLimit(int configured) {
        return backlogged ? Math.max(1, configured / 5) : configured;
    }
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
        AlertState state = evaluate();
        String previous = lastAlert.getAndSet(state.signature());
        if (state.signature().isEmpty()) {
            if (!previous.isEmpty()) {
                log.info("MQ队列告警已恢复: {}", previous);
            }
            return;
        }
        if (!state.signature().equals(previous)) {
            log.warn("MQ队列告警: {}", String.join("；", state.messages()));
        }
    }

    /** 读取 broker 水位并计算告警；broker 不可用时降级为一条 ERROR 告警 */
    public AlertState evaluate() {
        try {
            long parse = pending(KafkaTopicConfig.PARSE_TOPIC, KafkaTopicConfig.PARSE_GROUP, false);
            long eval = pending(KafkaTopicConfig.EVAL_TOPIC, KafkaTopicConfig.EVAL_GROUP, false);
            backlogged = Math.max(parse, eval) > backlogWarnThreshold;
            AlertState core = evaluate(parse, eval,
                    pending(KafkaTopicConfig.PARSE_DLT_TOPIC, KafkaTopicConfig.PARSE_GROUP, true),
                    pending(KafkaTopicConfig.EVAL_DLT_TOPIC, KafkaTopicConfig.EVAL_GROUP, true));
            return extra(core, pending(eventTopic, eventGroup, false),
                    pending(BehaviorFeatureFlow.TOPIC, "aies-behavior-feature-v1", false),
                    pending(eventTopic + ".dlt", eventGroup, true),
                    pending(BehaviorFeatureFlow.TOPIC + ".dlt", "aies-behavior-feature-v1", true));
        } catch (RuntimeException e) {
            backlogged = true;
            List<String> messages = List.of("队列水位读取失败: " + e.getMessage());
            return new AlertState(true, "ERROR", String.join("|", messages), messages);
        }
    }

    /** broker 完全不可达时的告警快照（监控页复用，避免把断开误报成 OK） */
    public AlertState extra(AlertState core, long events, long features, long eventDlt, long featureDlt) {
        List<String> messages = new ArrayList<>(core.messages());
        if (events > backlogWarnThreshold) {
            messages.add("提交事件积压 " + events + " 条");
        }
        if (features > backlogWarnThreshold) {
            messages.add("行为特征积压 " + features + " 条");
        }
        if (eventDlt >= dlqWarnThreshold) {
            messages.add("提交事件死信 " + eventDlt + " 条");
        }
        if (featureDlt >= dlqWarnThreshold) {
            messages.add("行为特征死信 " + featureDlt + " 条");
        }
        boolean error = "ERROR".equals(core.level()) || Math.max(eventDlt, featureDlt) >= dlqWarnThreshold;
        return new AlertState(!messages.isEmpty(), messages.isEmpty() ? "OK" : error ? "ERROR" : "WARN",
                String.join("|", messages), List.copyOf(messages));
    }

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
     * @param alert 是否触发告警
     * @param level 告警级别
     * @param signature 告警状态去重标识
     * @param messages 告警详情
     */
    public record AlertState(boolean alert, String level, String signature, List<String> messages) {
    }
}
