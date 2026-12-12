package com.aies.service;

import com.aies.model.SubmissionEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
 * 与 RabbitMQ 解析命令消息解耦——Kafka 发送失败只记日志，绝不反噬提交接口。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "aies.kafka", name = "enabled", havingValue = "true")
public class KafkaEventProducer {

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final KafkaEventStore eventStore;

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
        String key = String.valueOf(submissionId);
        try {
            kafkaTemplate.send(topic, key, event).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("Kafka事件发布失败: eventId={} submissionId={} err={}",
                            eventId, submissionId, ex.getMessage());
                    return;
                }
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
        return eventId;
    }
}
