package com.aies.config;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerInterceptor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.RecordInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 在应用线程池和 Kafka 消息头中传播请求号，并在处理结束后恢复上下文。
 * @author Codex
 */
@Configuration
public class TracePropagation {
    private static final String VALID_ID = "[A-Za-z0-9._-]{1,64}";
    private static final String TRACE = "traceId";
    private static final String HEADER = "X-Request-Id";

    public static Runnable wrap(Runnable task) {
        String captured = MDC.get(TRACE);
        return () -> {
            String previous = MDC.get(TRACE);
            set(captured);
            try {
                task.run();
            } finally {
                set(previous);
            }
        };
    }

    private static void set(String id) {
        if (id != null && id.matches(VALID_ID)) {
            MDC.put(TRACE, id);
        } else {
            MDC.remove(TRACE);
        }
    }

    @Bean
    public RecordInterceptor<Object, Object> traceConsumer() {
        return new RecordInterceptor<>() {
            @Override
            public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                             Consumer<Object, Object> consumer) {
                var header = record.headers().lastHeader(HEADER);
                set(header == null || header.value() == null ? null
                        : new String(header.value(), StandardCharsets.UTF_8));
                return record;
            }

            @Override
            public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
                MDC.remove(TRACE);
            }
        };
    }

    public static class Sender implements ProducerInterceptor<Object, Object> {
        @Override
        public ProducerRecord<Object, Object> onSend(ProducerRecord<Object, Object> record) {
            String id = MDC.get(TRACE);
            if (id != null) {
                record.headers().remove(HEADER).add(HEADER, id.getBytes(StandardCharsets.UTF_8));
            }
            return record;
        }

        @Override
        public void onAcknowledgement(RecordMetadata metadata, Exception exception) {
        }

        @Override
        public void close() {
        }

        @Override
        public void configure(Map<String, ?> configs) {
        }
    }
}
