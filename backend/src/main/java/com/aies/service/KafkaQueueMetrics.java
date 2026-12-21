package com.aies.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Kafka 侧队列水位读取（原生 AdminClient）。
 *
 * <p>Kafka 没有「待消费消息数」的直接指标，这里用标准口径换算：
 * 主主题的「待消费」= 各分区 end offset 之和 − 该消费组已提交 offset 之和（consumer lag）；
 * 死信主题没有消费组，直接以各分区 end offset 之和作为死信条数。
 * 消费者数取 describeConsumerGroups 的活跃成员数。</p>
 *
 * <p>所有 broker 调用都带 3 秒超时并完整兜底：Kafka 不可用时返回
 * available=false，管理端监控页与告警巡检照常返回数据库侧数据，不拖垮后台接口。</p>
 */
@Slf4j
@Component
public class KafkaQueueMetrics {
    private static final int ADMIN_CONFIG_SIZE = 3;

    private static final int TIMEOUT_SECONDS = 3;

    @Value("${spring.kafka.bootstrap-servers:localhost:9092}")
    private String bootstrapServers;

    /** broker 连通性探测 */
    public boolean available() {
        try (Admin admin = client()) {
            admin.describeCluster().nodes().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            log.warn("Kafka broker 不可达: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 读取单个主题的水位。
     *
     * @param topic       主题名
     * @param groupId     消费组（主主题算 lag 用）
     * @param deadLetter  true=死信主题，按当前保留的起止位点差估算，重放不清除历史记录
     */
    public Snapshot snapshot(String topic, String groupId, boolean deadLetter) {
        try (Admin admin = client()) {
            TopicDescription description = admin.describeTopics(Collections.singletonList(topic))
                    .topicNameValues().get(topic).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            Map<TopicPartition, OffsetSpec> request = new HashMap<>(description.partitions().size());
            description.partitions().forEach(p ->
                    request.put(new TopicPartition(topic, p.partition()), OffsetSpec.latest()));
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> ends =
                    admin.listOffsets(request).all().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

            Map<TopicPartition, OffsetAndMetadata> committed = Collections.emptyMap();
            if (!deadLetter) {
                committed = admin.listConsumerGroupOffsets(groupId)
                        .partitionsToOffsetAndMetadata().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            request.replaceAll((partition, spec) -> OffsetSpec.earliest());
            var starts = admin.listOffsets(request).all().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            long pending = 0L;
            for (Map.Entry<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> entry : ends.entrySet()) {
                long end = entry.getValue().offset();
                OffsetAndMetadata meta = committed.get(entry.getKey());
                long start = starts.get(entry.getKey()).offset();
                long done = deadLetter || meta == null ? start : Math.max(start, meta.offset());
                pending += Math.max(0L, end - done);
            }

            int consumers = 0;
            if (!deadLetter) {
                try {
                    consumers = admin.describeConsumerGroups(Collections.singletonList(groupId))
                            .all().get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            .get(groupId).members().size();
                } catch (Exception e) {
                    log.debug("消费组 {} 暂无活跃成员: {}", groupId, e.getMessage());
                }
            }
            return new Snapshot(true, toInt(pending), consumers, null);
        } catch (Exception e) {
            log.warn("MQ监控读取主题水位失败: topic={} err={}", topic, e.getMessage());
            return new Snapshot(false, null, null, "无法连接 Kafka broker");
        }
    }

    private Admin client() {
        Map<String, Object> config = new HashMap<>(ADMIN_CONFIG_SIZE);
        config.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        config.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 3000);
        config.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 3000);
        return Admin.create(config);
    }

    private static Integer toInt(long value) {
        return (int) Math.min(value, Integer.MAX_VALUE);
    }

    /**
     * 主题水位快照：available=false 时 error 说明原因
     *
     * @param available 队列指标是否可用
     * @param pending 积压消息数
     * @param consumers 消费者数量
     * @param error 获取指标失败的原因
     */
    public record Snapshot(boolean available, Integer pending, Integer consumers, String error) {
    }
}
