package com.aies.config;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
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
 * Kafka 消息中间件拓扑（统一承载解析/评价命令消息与领域事件）。
 *
 * <p>本项目所有异步链路均使用 Kafka：
 * <pre>
 * SubmissionService(事务提交后) --aies.parse.commands--> ParseWorker
 * ParseWorker(SUCCESS 后)      --aies.eval.commands --> EvaluationWorker
 * 重评/补偿/重放                --以上两个主题--------> 对应 Worker
 * 旁路领域事件                  --aies.submission.events--> KafkaEventConsumer
 * 任一消费失败重试 2 次仍失败 --> 原主题名 + ".dlt" 死信主题
 * </pre>
 *
 * <p>可靠性口径：① 生产者 acks=all + 幂等（application.yml）；② 每条消息以
 * submissionId 为 key，同一提交稳定落在同一分区，分区内保序；③ 手动 ack，
 * 业务处理成功才提交 offset；④ 未捕获异常交给全局 CommonErrorHandler，
 * 固定退避重试 2 次后由 DeadLetterPublishingRecoverer 写入 .dlt 主题保留现场；
 * ⑤ 消费幂等由 MqProcessingGuard 的 Redis 单飞锁兜底（Kafka 只保证至少一次）。</p>
 */
@Slf4j
@Configuration
public class KafkaTopicConfig {

    /** 解析命令主题：UC-16 上传 PENDING → 解析 Worker → SUCCESS/FAILED */
    public static final String PARSE_TOPIC = "aies.parse.commands";
    /** 评价命令主题：UC-20 解析 SUCCESS → 评价 Worker → LLM 评分 */
    public static final String EVAL_TOPIC = "aies.eval.commands";
    /** 死信主题统一后缀，与全局错误处理器规则一致 */
    public static final String DLT_SUFFIX = ".dlt";
    public static final String PARSE_DLT_TOPIC = PARSE_TOPIC + DLT_SUFFIX;
    public static final String EVAL_DLT_TOPIC = EVAL_TOPIC + DLT_SUFFIX;

    /** 消费组：不同组各自维护 offset，互不干扰 */
    public static final String PARSE_GROUP = "aies-parse-worker-group";
    public static final String EVAL_GROUP = "aies-eval-worker-group";
    public static final String EVENT_GROUP = "aies-event-group";

    @Bean
    public NewTopic parseCommandTopic() {
        return TopicBuilder.name(PARSE_TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic parseCommandDltTopic() {
        return TopicBuilder.name(PARSE_DLT_TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic evalCommandTopic() {
        return TopicBuilder.name(EVAL_TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic evalCommandDltTopic() {
        return TopicBuilder.name(EVAL_DLT_TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic submissionEventTopic(@Value("${aies.kafka.topic}") String topic) {
        return TopicBuilder.name(topic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic submissionEventDltTopic(@Value("${aies.kafka.dlt-topic}") String dltTopic) {
        return TopicBuilder.name(dltTopic).partitions(3).replicas(1).build();
    }

    /** 启动时把所有 NewTopic 声明同步到 broker（KafkaAdmin 幂等，已存在不重复创建） */
    @Bean
    public ApplicationRunner kafkaTopicInitializer(KafkaAdmin kafkaAdmin) {
        return args -> {
            try {
                kafkaAdmin.initialize();
                log.info("Kafka 主题初始化完成（已同步到 broker）");
            } catch (Exception e) {
                log.warn("Kafka 主题初始化失败（broker 未就绪？）: {}", e.getMessage());
            }
        };
    }

    /**
     * 全局消费失败处理：重试 2 次后投递到「原主题 + .dlt」。
     * Spring Boot 会把该 CommonErrorHandler 自动注入默认的 kafkaListenerContainerFactory，
     * 因此解析/评价/事件三类监听器共用同一套重试与死信策略。
     */
    @Bean
    public CommonErrorHandler kafkaCommonErrorHandler(KafkaTemplate<?, ?> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, ex) -> new TopicPartition(record.topic() + DLT_SUFFIX, record.partition()));
        recoverer.setFailIfSendResultIsError(true);
        recoverer.setWaitForSendResultTimeout(java.time.Duration.ofSeconds(30));
        var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));
        handler.setCommitRecovered(true);
        return handler;
    }
}
