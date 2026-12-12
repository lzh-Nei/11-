package com.aies.service;

import com.aies.model.SubmissionEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Kafka 事件消费者（@KafkaListener + 手动 ack + Redis 幂等）。
 *
 * <p><b>Redis × Kafka 联动（答辩重点）：</b>Kafka 只保证"至少一次投递"，重复消费由
 * {@link MqProcessingGuard}（setIfAbsent 单飞锁 + Lua 比对 token 解锁）在 Redis 侧兜底；
 * 消费明细再写回 Redis 账本供接口查询。这复用了项目里 RabbitMQ 消费链的同一套幂等组件，
 * 说明 Redis 不只是缓存，还是分布式协调部件。</p>
 *
 * <p>失败不 ack → DefaultErrorHandler 固定退避重试 2 次 → 仍失败进死信主题
 * aies.submission.events.dlt，与 RabbitMQ 的 DLQ 思路一致但机制不同（Kafka 无原生 DLQ，
 * 由 DeadLetterPublishingRecoverer 实现）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "aies.kafka", name = "enabled", havingValue = "true")
public class KafkaEventConsumer {

    private final MqProcessingGuard processingGuard;
    private final KafkaEventStore eventStore;

    @Value("${aies.kafka.idempotent-lock-seconds:300}")
    private long lockSeconds;

    @KafkaListener(topics = "${aies.kafka.topic}",
            groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "kafkaListenerContainerFactory")
    public void onMessage(ConsumerRecord<String, SubmissionEvent> record, Acknowledgment ack) {
        SubmissionEvent event = record.value();
        if (event == null || event.eventId() == null) {
            log.warn("Kafka脏消息（value为空）跳过: partition={} offset={}",
                    record.partition(), record.offset());
            ack.acknowledge();
            return;
        }

        String lockKey = "kafka:event:" + event.eventId();
        String token = processingGuard.tryLock(lockKey, Duration.ofSeconds(lockSeconds));
        if (token == null) {
            eventStore.recordDuplicate();
            log.info("Kafka重复事件已跳过（Redis单飞锁命中）: eventId={}", event.eventId());
            ack.acknowledge();
            return;
        }
        try {
            eventStore.recordConsumed(event, record.partition(), record.offset());
            log.info("Kafka事件已消费: eventId={} type={} submissionId={} partition={} offset={}",
                    event.eventId(), event.eventType(), event.submissionId(),
                    record.partition(), record.offset());
            ack.acknowledge();
        } catch (RuntimeException e) {
            eventStore.recordFailed();
            log.error("Kafka事件消费失败（进入重试/死信主题）: eventId={} err={}",
                    event.eventId(), e.getMessage());
            throw e;
        } finally {
            processingGuard.unlock(lockKey, token);
        }
    }
}
