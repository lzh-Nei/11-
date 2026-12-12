package com.aies.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;

/**
 * Kafka 业务事件体（事件总线：提交域发布 → 事件消费组订阅）。
 *
 * <p>与 RabbitMQ 的 {@link ParseMessage} 分工不同：RabbitMQ 承载"解析/评价"命令消息
 * （worker 长任务、需状态机与死信重放），Kafka 承载"发生了什么"的领域事件
 * （可重复订阅、按分区保序、可回放），供审计、统计与后续扩展消费者使用。</p>
 *
 * <p><b>消息契约：</b>key = submissionId（同一提交的事件落到同一分区，保证分区内有序）；
 * 幂等键 = eventId，消费端以 Redis 单飞锁去重（见 KafkaEventConsumer）；
 * 序列化为 JSON（JsonSerializer / JsonDeserializer），不依赖 Java 原生序列化。</p>
 *
 * @param eventId      事件唯一标识（UUID32），幂等去重依据
 * @param submissionId 提交记录 id，同时作为 Kafka 消息 key
 * @param eventType    事件类型（SUBMITTED / REPLAYED / DEMO）
 * @param studentId    提交学生 id
 * @param taskId       所属任务 id
 * @param occurredAt   事件发生时间
 * @param traceId      链路追踪号（与 RequestTraceFilter 的 X-Request-Id 对齐）
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SubmissionEvent(String eventId, long submissionId, String eventType,
                              long studentId, long taskId, LocalDateTime occurredAt,
                              String traceId) {
}
