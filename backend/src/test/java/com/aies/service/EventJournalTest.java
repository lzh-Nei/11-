package com.aies.service;

import com.aies.config.FileStoreProperties;
import com.aies.model.EvalMessage;
import com.aies.model.SubmissionEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventJournalTest {
    @Test
    @SuppressWarnings("unchecked")
    void failedSendRetainsCommandUntilBrokerConfirmation(@TempDir Path root) throws Exception {
        var config = new FileStoreProperties();
        config.setBaseDir(root.toString());
        var journal = new EventJournal(config, new ObjectMapper());
        org.springframework.kafka.core.KafkaTemplate<String, Object> kafka =
                org.mockito.Mockito.mock(org.springframework.kafka.core.KafkaTemplate.class);
        var guard = org.mockito.Mockito.mock(MqProcessingGuard.class);
        var publisher = new MqCommandPublisher(kafka, journal, guard);
        var command = new EvalMessage(9, 2);
        var result = org.mockito.Mockito.mock(org.springframework.kafka.support.SendResult.class,
                org.mockito.Mockito.RETURNS_DEEP_STUBS);
        org.mockito.Mockito.when(kafka.send("aies.eval.commands", "9", command))
                .thenReturn(java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("offline")))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(result));
        publisher.sendEval(command);
        Path file = journal.due(Instant.now().plusSeconds(1), ".eval").get(0);
        java.nio.file.Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1));
        org.mockito.Mockito.when(guard.tryLockStrict(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).thenReturn("locked");
        publisher.retryUnconfirmed();
        org.mockito.Mockito.verify(kafka, org.mockito.Mockito.times(2)).send("aies.eval.commands", "9", command);
        assertTrue(journal.due(Instant.now().plusSeconds(1), ".eval").isEmpty());
    }

    @Test
    void duplicateAfterUnlockOnlyCountsOnce(@TempDir Path root) {
        var config = new FileStoreProperties();
        config.setBaseDir(root.toString());
        var mapper = new ObjectMapper();
        var journal = new EventJournal(config, mapper);
        var redis = org.mockito.Mockito.mock(org.springframework.data.redis.core.StringRedisTemplate.class,
                org.mockito.Mockito.RETURNS_DEEP_STUBS);
        var store = new KafkaEventStore(redis, mapper, journal);
        var event = new SubmissionEvent("retry", 8, "SUBMITTED", 4, 1, null, null);
        journal.finish(event.eventId());
        store.recordConsumed(event, 0, 3L);
        org.mockito.Mockito.verify(redis.opsForValue()).increment("aies:kafka:stat:duplicate");
        org.mockito.Mockito.verify(redis.opsForValue(), org.mockito.Mockito.never())
                .increment("aies:kafka:stat:consumed");
    }
    @Test
    void recoversAfterRestartAndKeepsOriginalVersion(@TempDir Path path) throws Exception {
        var config = new FileStoreProperties();
        config.setBaseDir(path.toString());
        var mapper = new ObjectMapper();
        var first = new EventJournal(config, mapper);
        var second = new EventJournal(config, mapper);
        first.stage("job", ".eval", new EvalMessage(7, 3));
        var file = second.due(Instant.now().plusSeconds(1), ".eval").get(0);
        assertEquals(new EvalMessage(7, 3), second.read(file, EvalMessage.class));
        second.confirmed("job", ".eval");
        assertTrue(first.due(Instant.now().plusSeconds(1), ".eval").isEmpty());
    }

    @Test
    void receiptSurvivesRestart(@TempDir Path path) throws Exception {
        var config = new FileStoreProperties();
        config.setBaseDir(path.toString());
        var mapper = new ObjectMapper();
        var journal = new EventJournal(config, mapper);
        var event = new SubmissionEvent("sample", 5, "SUBMITTED", 2, 3, null, null);
        journal.stage(event);
        assertEquals(event, journal.read(journal.due(Instant.now().plusSeconds(1)).get(0)));
        journal.confirmed("sample");
        assertFalse(journal.consumed("sample"));
        journal.finish("sample");
        assertTrue(new EventJournal(config, mapper).consumed("sample"));
    }
}
