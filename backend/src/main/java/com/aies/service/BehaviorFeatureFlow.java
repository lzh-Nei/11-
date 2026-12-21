package com.aies.service;

import com.aies.model.BehaviorSignal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * 仅传递用户编号和刷新标记，不在 Kafka 中传播用户搜索词。
 * @author Codex
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BehaviorFeatureFlow {
    public static final String TOPIC = "aies.behavior.features";
    private final KafkaTemplate<String, Object> kafka;
    private final RecommendationFeatures features;
    private final StringRedisTemplate redis;

    @Async("behaviorExecutor")
    public void publish(BehaviorSignal signal) {
        try {
            kafka.send(TOPIC, Long.toString(signal.userId()), signal).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("行为消息投递异常，直接重算特征: {}", ex.getClass().getSimpleName());
            try {
                apply(signal);
            } catch (RuntimeException failure) {
                log.warn("特征重算失败，等待后续事件或缓存过期", failure);
            }
        }
    }

    @KafkaListener(topics = TOPIC, groupId = "aies-behavior-feature-v1")
    public void consume(BehaviorSignal signal, Acknowledgment ack) {
        apply(signal);
        ack.acknowledge();
    }

    private void apply(BehaviorSignal signal) {
        features.refresh(signal.userId());
        if (signal.refreshList()) {
            redis.convertAndSend(RecommendationFeatures.CHANNEL, Long.toString(signal.userId()));
        }
    }
}
