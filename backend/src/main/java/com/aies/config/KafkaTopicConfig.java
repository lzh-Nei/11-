package com.aies.config;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Kafka 事件总线拓扑与可靠性配置（课程答辩 Kafka 部分）。
 *
 * <p><b>为什么条件装配：</b>项目原有的异步链是 RabbitMQ（RabbitConfig），Kafka 是加法式扩展。
 * 只有 {@code aies.kafka.enabled=true} 时才创建主题、监听器与接口；未安装 Kafka 时
 * 这些 Bean 完全不装配，IDEA 直接运行不受影响（KafkaAdmin 的 auto-create 在 yml 中恒为
 * false，避免启动时连 broker 失败拖垮上下文）。</p>
 *
 * <p><b>拓扑：</b>
 * <pre>
 * [业务/演示接口] --KafkaTemplate.send(key=submissionId)-->
 *     aies.submission.events（3 分区，副本 1）
 *        --@KafkaListener(group=aies-event-group, 手动 ack)-->
 *            KafkaEventConsumer（Redis 单飞锁幂等 + 事件落 Redis）
 *                失败重试 2 次（1s 间隔）后 --> aies.submission.events.dlt（死信主题）
 * </pre>
 * 分区数 3：同一 submissionId 作 key 时落入固定分区，保证该提交的事件顺序；
 * 消费组可横向扩容到 3 个实例并行消费。</p>
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "aies.kafka", name = "enabled", havingValue = "true")
public class KafkaTopicConfig {

    /** 死信主题后缀不使用默认 .DLT：统一走 aies.kafka.dlt-topic 配置，便于运维检索 */
    @Bean
    public NewTopic submissionEventTopic(@Value("${aies.kafka.topic}") String topic) {
        return TopicBuilder.name(topic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic submissionEventDltTopic(@Value("${aies.kafka.dlt-topic}") String dltTopic) {
        return TopicBuilder.name(dltTopic).partitions(3).replicas(1).build();
    }

    /**
     * yml 中 spring.kafka.admin.auto-create=false（保启动），启用 Kafka 后由本 Runner 显式建主题。
     */
    @Bean
    public ApplicationRunner kafkaTopicInitializer(KafkaAdmin kafkaAdmin) {
        return args -> {
            try {
                kafkaAdmin.initialize();
                log.info("Kafka 主题初始化完成（NewTopic 声明已同步到 broker）");
            } catch (Exception e) {
                log.warn("Kafka 主题初始化失败（broker 未就绪？）: {}", e.getMessage());
            }
        };
    }

    /**
     * 消费失败处理：固定退避重试 2 次，仍失败由 DeadLetterPublishingRecoverer 投递死信主题。
     * Spring Boot 会把该 CommonErrorHandler 自动注入 KafkaListenerContainerFactory。
     */
    @Bean
    public CommonErrorHandler kafkaCommonErrorHandler(KafkaTemplate<?, ?> kafkaTemplate,
                                                     @Value("${aies.kafka.dlt-topic}") String dltTopic) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, ex) -> new TopicPartition(dltTopic, record.partition()));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));
    }
}
