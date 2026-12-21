package com.aies.service;

import com.aies.model.SubmissionEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Kafka 事件生产者（Spring Kafka / KafkaTemplate）。
 *
 * <p>发送口径：key = submissionId → 同一提交的事件稳定落在同一分区（分区内有序）；
 * value = SubmissionEvent JSON；acks=all + enable.idempotence=true（yml）保证不丢不重；
 * 异步回调记录 partition/offset 并把发布数写 Redis 账本。</p>
 *
 * <p>业务接入点：SubmissionService#dispatchParseMessage 事务提交后"顺带"发布领域事件，
 * 与 Kafka 解析命令主题解耦——Kafka 发送失败只记日志，绝不反噬提交接口。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaEventProducer {

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final KafkaEventStore eventStore;
    private final EventJournal journal;
    private final MqProcessingGuard guard;

    @Value("${aies.kafka.topic}")
    private String topic;

    /**
     * 发布一条提交领域事件。
     *
     * @return eventId（幂等键，可用于在 Redis 账本里查询该事件）
     */
    public String publish(long submissionId, long studentId, long taskId, String eventType) {
        String eventId = UUID.randomUUID().toString().replace("-", "");
        SubmissionEvent event = new SubmissionEvent(eventId, submissionId, eventType,
                studentId, taskId, LocalDateTime.now(), MDC.get("traceId"));
        try {
            journal.stage(event);
        } catch (RuntimeException ex) {
            log.error("事件暂存失败，尝试直接投递 eventId={}", eventId, ex);
        }
        dispatch(event);
        return eventId;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30000L, initialDelay = 30000L)
    public void retryPending() throws java.io.IOException {
        String key = "event-retry";
        String token = guard.tryLockStrict(key, java.time.Duration.ofMinutes(2));
        if (token == null) {
            return;
        }
        try {
            for (var file : journal.due(java.time.Instant.now().minusSeconds(150))) {
                try {
                    dispatch(journal.read(file));
                } catch (Exception ex) {
                    log.warn("事件恢复失败，下轮重试", ex);
                }
            }
        } finally {
            guard.unlock(key, token);
        }
    }

    private void dispatch(SubmissionEvent event) {
        String eventId = event.eventId();
        long submissionId = event.submissionId();
        String key = String.valueOf(submissionId);
        try {
            kafkaTemplate.send(topic, key, event).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("Kafka事件发布失败: eventId={} submissionId={} err={}",
                            eventId, submissionId, ex.getMessage());
                    return;
                }
                journal.confirmed(eventId);
                eventStore.recordPublished();
                log.info("Kafka事件已发布: eventId={} submissionId={} partition={} offset={}",
                        eventId, submissionId,
                        result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset());
            });
        } catch (RuntimeException e) {
            // 事件总线属于旁路能力：不可用不影响主流程
            log.error("Kafka事件发送异常（主流程不受影响）: eventId={} err={}",
                    eventId, e.getMessage());
        }
    }
}
