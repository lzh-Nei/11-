package com.aies.config;

import com.aies.realtime.RealtimeWebSocketHandler;
import com.aies.service.BehaviorFeatureFlow;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.charset.StandardCharsets;

/**
 * 两个应用实例都接收刷新信号，实际 WebSocket 会话仅由其所属实例推送。
 * @author Codex
 */
@Configuration
public class BehaviorFeatureConfig {
    @Bean
    public NewTopic behaviorTopic() {
        return TopicBuilder.name(BehaviorFeatureFlow.TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic behaviorDeadLetterTopic() {
        return TopicBuilder.name(BehaviorFeatureFlow.TOPIC + KafkaTopicConfig.DLT_SUFFIX)
                .partitions(3).replicas(1).build();
    }

    @Bean
    public ThreadPoolTaskExecutor behaviorExecutor() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setTaskDecorator(TracePropagation::wrap);
        pool.setCorePoolSize(2);
        pool.setMaxPoolSize(4);
        pool.setQueueCapacity(256);
        pool.setThreadNamePrefix("behavior-");
        return pool;
    }

    @Bean
    public RedisMessageListenerContainer recommendationChanges(RedisConnectionFactory connection,
            RealtimeWebSocketHandler sockets,
            @org.springframework.beans.factory.annotation.Qualifier("behaviorExecutor") ThreadPoolTaskExecutor pool) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connection);
        container.setTaskExecutor(pool);
        container.addMessageListener((message, pattern) -> sockets.receive(message.getBody()),
                new ChannelTopic(RealtimeWebSocketHandler.CHANNEL));
        container.addMessageListener((message, pattern) -> {
            String id = new String(message.getBody(), StandardCharsets.UTF_8);
            sockets.sendToUser(Long.parseLong(id), "recommend.updated", java.util.Map.of());
        }, new ChannelTopic(com.aies.service.RecommendationFeatures.CHANNEL));
        return container;
    }
}
