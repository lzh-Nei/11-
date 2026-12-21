package com.aies.service;

import com.aies.config.KafkaTopicConfig;
import com.aies.dto.admin.AdminDtos.MqAlertVO;
import com.aies.dto.admin.AdminDtos.MqEventVO;
import com.aies.dto.admin.AdminDtos.MqMonitorVO;
import com.aies.dto.admin.AdminDtos.MqQueueVO;
import com.aies.dto.admin.AdminDtos.MqStatsVO;
import com.aies.entity.EvaluationResult;
import com.aies.entity.Submission;
import com.aies.entity.Task;
import com.aies.entity.User;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.UserMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端消息队列监控（system:config）：只读观察，不消费、不声明、不改主题。
 *
 * <p>主题水位经 KafkaQueueMetrics 从 broker 读取「消费滞后量（lag）」与活跃消费者数；
 * 数据库侧按 submission.parse_status 与 evaluation_result.status 汇总流水。
 * Kafka 不可用时接口仍返回数据库部分，主题侧以 available=false + error 呈现，
 * 避免监控页拖垮后台接口。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MqMonitorService {

    private static final int RECENT_LIMIT = 12;
    private static final String PARTITION_KEY = "submissionId";

    /** 评价失败告警窗口（分钟） */
    private static final int FAIL_ALERT_WINDOW_MIN = 30;

    private final KafkaQueueMetrics queueMetrics;
    private final SubmissionMapper submissionMapper;
    private final EvaluationResultMapper evaluationResultMapper;
    private final TaskMapper taskMapper;
    private final UserMapper userMapper;
    private final MqAlertMonitor alertMonitor;

    @Value("${spring.kafka.bootstrap-servers:localhost:9092}")
    private String bootstrapServers;

    @Value("${aies.kafka.topic:aies.submission.events}")
    private String eventTopic = "aies.submission.events";
    @Value("${spring.kafka.consumer.group-id:aies-event-group}")
    private String eventGroup = KafkaTopicConfig.EVENT_GROUP;

    public MqMonitorVO status() {
        List<MqQueueVO> queues = new ArrayList<>(8);
        queues.add(queueInfo("parse", "文件解析主题", KafkaTopicConfig.PARSE_TOPIC,
                KafkaTopicConfig.PARSE_GROUP, false));
        queues.add(queueInfo("eval", "AI 评价主题", KafkaTopicConfig.EVAL_TOPIC,
                KafkaTopicConfig.EVAL_GROUP, false));
        // 死信主题同样纳入监控：积压意味着有消息重试耗尽，需要人工处置
        queues.add(queueInfo("parseDlq", "解析死信主题", KafkaTopicConfig.PARSE_DLT_TOPIC,
                KafkaTopicConfig.PARSE_GROUP, true));
        queues.add(queueInfo("evalDlq", "评价死信主题", KafkaTopicConfig.EVAL_DLT_TOPIC,
                KafkaTopicConfig.EVAL_GROUP, true));
        String group = "aies-behavior-feature-v1";
        String feature = BehaviorFeatureFlow.TOPIC;
        queues.add(queueInfo("event", "作业提交事件", eventTopic, eventGroup, false));
        queues.add(queueInfo("feature", "行为特征计算", feature, group, false));
        queues.add(queueInfo("eventDlq", "提交事件死信", eventTopic + ".dlt", eventGroup, true));
        queues.add(queueInfo("featureDlq", "行为特征死信", feature + ".dlt", group, true));
        boolean connected = queues.stream().anyMatch(MqQueueVO::available);
        // broker 断开时不能被当成「无积压 → OK」：直接升级为 ERROR 告警
        MqAlertMonitor.AlertState alert = connected
                ? alertMonitor.evaluate(
                        readyCount(queues, "parse"), readyCount(queues, "eval"),
                        readyCount(queues, "parseDlq"), readyCount(queues, "evalDlq"))
                : alertMonitor.brokerDown();
        alert = alertMonitor.extra(alert, readyCount(queues, "event"), readyCount(queues, "feature"),
                readyCount(queues, "eventDlq"), readyCount(queues, "featureDlq"));
        if (connected && queues.stream().anyMatch(q -> !q.available())) {
            var messages = new ArrayList<>(alert.messages());
            messages.add("部分主题不可用，请检查分区和消费组");
            alert = new MqAlertMonitor.AlertState(true, "ERROR", String.join("|", messages), messages);
        }
        // 队列无积压但评价持续失败（LLM不可达/指标缺失等）时，监控页必须给出告警
        long recentFailed = recentEvaluationFailures();
        if (recentFailed > 0) {
            List<String> messages = new ArrayList<>(alert.messages());
            messages.add("近" + FAIL_ALERT_WINDOW_MIN + "分钟评价失败 " + recentFailed + " 条");
            alert = new MqAlertMonitor.AlertState(true,
                    "ERROR".equals(alert.level()) ? "ERROR" : "WARN",
                    String.join("|", messages), List.copyOf(messages));
        }
        return new MqMonitorVO(connected, bootstrapServers, LocalDateTime.now(),
                queues, new MqAlertVO(alert.alert(), alert.level(), alert.messages()),
                stats(), recentEvents());
    }

    /** 近期评价失败条数：主题侧看不出问题（快速失败消息不进死信），只能从结果表观测 */
    private long recentEvaluationFailures() {
        return evaluationResultMapper.selectCount(new LambdaQueryWrapper<EvaluationResult>()
                .eq(EvaluationResult::getStatus, "FAILED")
                .ge(EvaluationResult::getUpdateTime,
                        LocalDateTime.now().minusMinutes(FAIL_ALERT_WINDOW_MIN)));
    }

    /** 从已抓取的主题快照取待消费数，避免为告警重复查询 broker */
    private long readyCount(List<MqQueueVO> queues, String key) {
        return queues.stream().filter(q -> q.key().equals(key))
                .findFirst()
                .map(q -> q.readyMessages() == null ? 0L : q.readyMessages().longValue())
                .orElse(0L);
    }

    private MqQueueVO queueInfo(String key, String label, String topic,
                                String groupId, boolean deadLetter) {
        KafkaQueueMetrics.Snapshot snapshot = queueMetrics.snapshot(topic, groupId, deadLetter);
        return new MqQueueVO(key, label, topic, groupId, key.startsWith("feature") ? "userId" : PARTITION_KEY,
                snapshot.available(), snapshot.pending(), snapshot.consumers(), snapshot.error());
    }

    private MqStatsVO stats() {
        return new MqStatsVO(
                countSubmission("QUEUED"),
                countSubmission("SUCCESS"),
                countSubmission("FAILED"),
                countEvaluation("PENDING"),
                countEvaluation("AI_DONE"),
                countEvaluation("REVIEWED"),
                countEvaluation("FAILED"));
    }

    private long countSubmission(String status) {
        return submissionMapper.selectCount(new LambdaQueryWrapper<Submission>()
                .eq(Submission::getParseStatus, status));
    }

    private long countEvaluation(String status) {
        return evaluationResultMapper.selectCount(new LambdaQueryWrapper<EvaluationResult>()
                .eq(EvaluationResult::getStatus, status));
    }

    private List<MqEventVO> recentEvents() {
        List<Submission> submissions = submissionMapper.selectList(
                new LambdaQueryWrapper<Submission>()
                        .and(w -> w.eq(Submission::getCanceled, 0)
                                .or().isNull(Submission::getCanceled))
                        .orderByDesc(Submission::getCreateTime)
                        .last("LIMIT " + RECENT_LIMIT));
        if (submissions.isEmpty()) {
            return Collections.emptyList();
        }
        Map<Long, Task> tasks = byId(taskMapper.selectBatchIds(
                submissions.stream().map(Submission::getTaskId).filter(Objects::nonNull)
                        .collect(Collectors.toSet())), Task::getId);
        Map<Long, User> students = byId(userMapper.selectBatchIds(
                submissions.stream().map(Submission::getStudentId).filter(Objects::nonNull)
                        .collect(Collectors.toSet())), User::getId);
        Map<Long, EvaluationResult> results = evaluationResultMapper.selectList(
                        new LambdaQueryWrapper<EvaluationResult>()
                                .in(EvaluationResult::getSubmissionId,
                                        submissions.stream().map(Submission::getId)
                                                .collect(Collectors.toSet())))
                .stream().collect(Collectors.toMap(EvaluationResult::getSubmissionId,
                        Function.identity(), (a, b) -> a));
        return submissions.stream().map(s -> {
            Task task = tasks.get(s.getTaskId());
            User student = students.get(s.getStudentId());
            EvaluationResult result = results.get(s.getId());
            LocalDateTime updateTime = result != null && result.getUpdateTime() != null
                    ? result.getUpdateTime() : s.getCreateTime();
            return new MqEventVO(s.getId(), s.getFileName(),
                    student == null ? null : student.getRealName(),
                    task == null ? null : task.getTitle(),
                    s.getParseStatus(),
                    result == null ? null : result.getStatus(),
                    result == null ? null : result.getTotalScore(),
                    result == null ? null : result.getAiModel(),
                    updateTime);
        }).toList();
    }

    private <T> Map<Long, T> byId(List<T> rows, Function<T, Long> idGetter) {
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyMap();
        }
        return rows.stream().collect(Collectors.toMap(idGetter, Function.identity(), (a, b) -> a));
    }
}
