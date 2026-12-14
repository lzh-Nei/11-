package com.aies.service;

import org.apache.kafka.common.KafkaException;

import com.aies.entity.EvaluationResult;
import com.aies.entity.Submission;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.model.EvalMessage;
import com.aies.model.ParseMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 异步链超时补偿单测：解析 PENDING/QUEUED 重投、评价 PENDING 重投与 touch 互斥。
 */
@ExtendWith(MockitoExtension.class)
class AsyncRecoveryServiceTest {

    @Mock
    private SubmissionMapper submissionMapper;
    @Mock
    private EvaluationResultMapper evaluationResultMapper;
    @Mock
    private MqCommandPublisher commandPublisher;
    @InjectMocks
    private AsyncRecoveryService recoveryService;

    @Test
    void recoverStuckParsesShouldRepublishPendingAndQueued() {
        when(submissionMapper.selectStuckParses(any(), any(), eq(50)))
                .thenReturn(List.of(submission(1L, "PENDING"), submission(2L, "QUEUED")));

        int sent = recoveryService.recoverStuckParses(LocalDateTime.now(), 10, 30, 50);

        assertThat(sent).isEqualTo(2);
        verify(commandPublisher, times(2)).sendParse(any(ParseMessage.class));
    }

    @Test
    void parsePublishFailureShouldNotBreakBatch() {
        when(submissionMapper.selectStuckParses(any(), any(), eq(50)))
                .thenReturn(List.of(submission(1L, "PENDING"), submission(2L, "QUEUED")));
        doThrow(new KafkaException("broker down")).doNothing()
                .when(commandPublisher).sendParse(any(ParseMessage.class));

        int sent = recoveryService.recoverStuckParses(LocalDateTime.now(), 10, 30, 50);

        assertThat(sent).isEqualTo(1);
        verify(commandPublisher, times(2)).sendParse(any(ParseMessage.class));
    }

    @Test
    void recoverStuckEvaluationsShouldTouchThenPublish() {
        when(evaluationResultMapper.selectStuckPending(any(), eq(50)))
                .thenReturn(List.of(result(10L, 100L), result(11L, 101L)));
        when(evaluationResultMapper.touchPending(eq(10L), any())).thenReturn(1);
        when(evaluationResultMapper.touchPending(eq(11L), any())).thenReturn(0);

        int sent = recoveryService.recoverStuckEvaluations(LocalDateTime.now(), 15, 50);

        assertThat(sent).isEqualTo(1);
        verify(evaluationResultMapper).touchPending(eq(10L), any());
        verify(evaluationResultMapper).touchPending(eq(11L), any());
        verify(commandPublisher).sendEval(any(EvalMessage.class));
    }

    @Test
    void emptyCandidatesShouldNotPublish() {
        when(submissionMapper.selectStuckParses(any(), any(), eq(50))).thenReturn(List.of());
        when(evaluationResultMapper.selectStuckPending(any(), eq(50))).thenReturn(List.of());

        assertThat(recoveryService.recoverStuckParses(LocalDateTime.now(), 10, 30, 50)).isZero();
        assertThat(recoveryService.recoverStuckEvaluations(LocalDateTime.now(), 15, 50)).isZero();
        verifyNoInteractions(commandPublisher);
    }

    private Submission submission(long id, String status) {
        Submission submission = new Submission();
        submission.setId(id);
        submission.setParseStatus(status);
        return submission;
    }

    private EvaluationResult result(long id, long submissionId) {
        EvaluationResult result = new EvaluationResult();
        result.setId(id);
        result.setSubmissionId(submissionId);
        result.setStatus("PENDING");
        return result;
    }
}
