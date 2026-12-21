package com.aies.service;

import com.aies.dto.RecommendItemVO;
import com.aies.model.BehaviorSignal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.kafka.support.Acknowledgment;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class RecommendationFeaturesTest {
    static RecommendItemVO item(long id, String title, String code) {
        return new RecommendItemVO("task", id, title, "", "", "", code);
    }

    static SingleConnectionDataSource fixture() {
        var db = new SingleConnectionDataSource("jdbc:h2:mem:;MODE=MySQL", "sa", "", true);
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE behavior_event(id BIGINT PRIMARY KEY,user_id BIGINT,event_type VARCHAR(32),"
                + "object_type VARCHAR(16),object_id BIGINT,keyword VARCHAR(64),create_time TIMESTAMP DEFAULT NOW())");
        jdbc.execute("INSERT INTO behavior_event(id,user_id,event_type,object_type,object_id,keyword) VALUES "
                + "(1,7,'SEARCH','keyword',NULL,'redis'),(2,7,'TASK_VIEW','task',42,NULL),"
                + "(3,7,'RECOMMEND_CLICK','task',42,NULL),(4,7,'RECOMMEND_IMPRESSION','task',42,NULL),"
                + "(5,7,'RECOMMEND_IMPRESSION','task',41,NULL),(6,8,'TASK_VIEW','task',41,NULL),"
                + "(7,7,'SEARCH_CLICK','task',42,NULL)");
        jdbc.execute("UPDATE behavior_event SET create_time=DATEADD('DAY',-2,NOW()) WHERE id=7");
        return db;
    }

    @Test
    void recentActivityReordersOnlyVisibleTasksAndProtectsDeadline() {
        var db = fixture();
        try {
            var features = new RecommendationFeatures(new JdbcTemplate(db), null, new ObjectMapper());
            var profile = features.compute(7);
            assertThat(profile).isEqualTo(features.compute(7));
            assertThat(profile.activity()).isEqualTo(5);
            assertThat(features.summary(7L)).containsEntry("ctr", 0.5)
                    .doesNotContainKeys("words", "interests", "userId");
            assertThat(profile.ctr()).isEqualTo(0.5);
            assertThat(profile.interests()).containsExactly(Map.entry(42L, 7));
            var items = List.of(item(41, "A", "RELATED"), item(42, "B", "RELATED"),
                    item(43, "Redis 入门", "RELATED"), item(44, "C", "DUE_SOON"));
            assertThat(RecommendationFeatures.order(items, profile, Map.of("999", 200.0), 4))
                    .extracting(RecommendItemVO::objectId).containsExactly(44L, 42L, 43L, 41L);
            assertThat(RecommendationFeatures.order(items, features.compute(8), Map.of(), 2))
                    .extracting(RecommendItemVO::objectId).containsExactly(44L, 41L);
        } finally {
            db.destroy();
        }
    }

    @Test
    void coldStartAndHeatRespectCandidateScope() {
        var empty = RecommendationFeatures.aggregate(List.of());
        var items = List.of(item(41, "first", "RELATED"), item(42, "second", "RELATED"));
        assertThat(RecommendationFeatures.order(items, empty, Map.of(), 2)).isEqualTo(items);
        assertThat(RecommendationFeatures.order(items, empty, Map.of("42", 4.0, "99", 99.0), 1))
                .containsExactly(items.get(1));
    }

    @Test
    void impressionsNeverTriggerAnExposureRefreshLoop() {
        var features = mock(RecommendationFeatures.class);
        var redis = mock(StringRedisTemplate.class);
        var flow = new BehaviorFeatureFlow(null, features, redis);
        var ack = mock(Acknowledgment.class);
        flow.consume(new BehaviorSignal(7L, false), ack);
        verify(features).refresh(7L);
        verify(ack).acknowledge();
        verifyNoInteractions(redis);
        flow.consume(new BehaviorSignal(7L, true), mock(Acknowledgment.class));
        verify(redis).convertAndSend(RecommendationFeatures.CHANNEL, "7");
    }
}
