package com.aies.service;

import com.aies.config.KafkaTopicConfig;
import com.aies.model.EvalMessage;
import com.aies.model.ParseMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * 异步命令投递器（Kafka 版，替代原 RabbitTemplate / Spring AMQP）。
 *
 * <p>把「发解析命令」「发评价命令」收敛成两个语义化方法，屏蔽 topic / key 细节：
 * key 统一取 submissionId，保证同一提交的命令落在同一分区、分区内保序；
 * 发送结果通过 whenComplete 异步回调记录（对应原 publisher-confirm 的 nack 告警）。</p>
 *
 * <p>投递失败由各调用方捕获并保留 PENDING 状态，可经补偿扫描或管理端重放恢复，
 * 不反噬提交 / 重评接口。序列化由 yml 中的 JsonSerializer 完成，类型信息写入
 * Kafka 头，消费端据此还原 ParseMessage / EvalMessage。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MqCommandPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    /** UC-16：投递解析命令 */
    public void sendParse(ParseMessage message) {
        send(KafkaTopicConfig.PARSE_TOPIC, message.submissionId(), "parse", message);
    }

    /** UC-20 / E-03：投递评价命令 */
    public void sendEval(EvalMessage message) {
        send(KafkaTopicConfig.EVAL_TOPIC, message.submissionId(), "eval", message);
    }

    private void send(String topic, long submissionId, String kind, Object message) {
        String key = String.valueOf(submissionId);
        kafkaTemplate.send(topic, key, message).whenComplete((result, ex) -> {
            if (ex != null) {
                log.error("Kafka {} 命令未被 broker 确认: topic={} key={} err={}",
                        kind, topic, key, ex.getMessage());
            } else {
                log.debug("Kafka {} 命令已确认: topic={} partition={} offset={}",
                        kind, topic, result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset());
            }
        });
        log.info("Kafka {} 命令已投递: topic={} key={}", kind, topic, key);
    }
}
