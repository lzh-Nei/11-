package com.aies.kafka;

import com.aies.model.SubmissionEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Kafka 事件总线契约验证（课程答辩 Kafka 部分）：用 EmbeddedKafka 起真实 broker，
 * 验证 SubmissionEvent 的 JSON 序列化契约、key 分区语义与"生产→消费"闭环。
 *
 * <p>不加载 Spring Boot 应用上下文，因此不需要 MySQL / Redis / RabbitMQ 就绪，
 * 可在 CI 中独立运行：mvn -Dtest=KafkaEventFlowTest test。</p>
 */
@SpringJUnitConfig
@EmbeddedKafka(partitions = 1, topics = KafkaEventFlowTest.TOPIC)
class KafkaEventFlowTest {

    static final String TOPIC = "aies.test.events";

    @Autowired
    private EmbeddedKafkaBroker broker;

    /** 让 @SpringJUnitConfig 有确定的空配置（EmbeddedKafka 自身注册 broker Bean） */
    @Configuration
    static class Config {
    }

    @Test
    void publishAndConsumeSubmissionEvent() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        // Spring Boot 管理的 ObjectMapper 带 JavaTimeModule；此处显式注册以独立运行
        mapper.findAndRegisterModules();
        SubmissionEvent event = new SubmissionEvent("event-001", 7L, "SUBMITTED",
                3L, 1L, LocalDateTime.of(2026, 12, 12, 10, 0), "trace-001");

        Map<String, Object> producerProps = KafkaTestUtils.producerProps(broker);
        producerProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        producerProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        KafkaTemplate<String, String> template =
                new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(producerProps));
        template.send(TOPIC, String.valueOf(event.submissionId()),
                mapper.writeValueAsString(event)).get();

        Map<String, Object> consumerProps = KafkaTestUtils.consumerProps("test-group", "true", broker);
        consumerProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        consumerProps.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        Consumer<String, String> consumer =
                new DefaultKafkaConsumerFactory<String, String>(consumerProps).createConsumer();
        broker.consumeFromAnEmbeddedTopic(consumer, TOPIC);
        try {
            ConsumerRecord<String, String> record =
                    KafkaTestUtils.getSingleRecord(consumer, TOPIC, Duration.ofSeconds(20));
            assertEquals("7", record.key(), "key 必须是 submissionId，保证同提交分区有序");
            SubmissionEvent received = mapper.readValue(record.value(), SubmissionEvent.class);
            assertNotNull(received);
            assertEquals(event.eventId(), received.eventId());
            assertEquals(event.eventType(), received.eventType());
            assertEquals(event.submissionId(), received.submissionId());
            assertEquals(event.traceId(), received.traceId());
        } finally {
            consumer.close();
            template.destroy();
        }
    }
}
