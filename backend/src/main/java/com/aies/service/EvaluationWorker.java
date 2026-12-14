package com.aies.service;

import com.aies.config.KafkaTopicConfig;
import com.aies.entity.EvaluationResult;
import com.aies.entity.PromptTemplate;
import com.aies.entity.Submission;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.model.EvalMessage;
import com.aies.model.EvaluationOutcome;
import com.aies.realtime.RealtimeNotifier;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 评价 worker（UC-20：MQ系统内部链路消费者，03-03 §七"无REST触发接口"契约承载，W7-C2）。
 *
 * <p>链路：ParseWorker SUCCESS → eval.submit 消息 → 本worker → EvaluationService
 * 管道（LLM+Schema+重试）→ 事务双写（ADR-004）→ 留痕冷桶（事务后，红线R2）。</p>
 *
 * <p>可靠性口径（与 ParseWorker 同风格）：①幂等——result 已非 PENDING（AI_DONE/
 * REVIEWED/FAILED）直接跳过重复投递；②解析未SUCCESS的消息跳过（脏消息防御）；
 * ③管道内失败已收敛为 FAILED 落库后正常 ack；④事务回滚（DB故障）异常外抛→
 * 不requeue（application.yml default-requeue-rejected=false），submission 留
 * PENDING 可经 E-03 重评或重放工具恢复（登记口径）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EvaluationWorker {

    /** 单飞锁 TTL：覆盖 LLM 超时×重试的最长链路，异常退出后由超时补偿兜底 */
    private static final Duration LOCK_TTL = Duration.ofMinutes(60);

    private final SubmissionMapper submissionMapper;
    private final EvaluationResultMapper evaluationResultMapper;
    private final EvaluationService evaluationService;
    private final TraceRecorder traceRecorder;
    private final RealtimeNotifier realtimeNotifier;
    private final MqProcessingGuard processingGuard;

    /**
     * Kafka 消费入口：手动 ack。业务异常已由 {@link #onMessage} 收敛为 FAILED 并落库，
     * 正常结束即提交 offset；未捕获的运行时异常不 ack，交给全局 CommonErrorHandler
     * 重试 2 次后写入 {@code aies.eval.commands.dlt} 死信主题。
     */
    @KafkaListener(topics = KafkaTopicConfig.EVAL_TOPIC, groupId = KafkaTopicConfig.EVAL_GROUP,
            concurrency = "${mq.eval.concurrency:1}")
    public void onKafkaMessage(ConsumerRecord<String, EvalMessage> record, Acknowledgment ack) {
        try {
            onMessage(record.value());
            ack.acknowledge();
        } catch (RuntimeException e) {
            log.warn("评价命令处理失败，交给重试/死信主题: partition={} offset={} err={}",
                    record.partition(), record.offset(), e.getMessage());
            throw e;
        }
    }

    public void onMessage(EvalMessage message) {
        if (message == null || message.submissionId() <= 0) {
            log.warn("评价消息非法，跳过: {}", message);
            return;
        }
        long submissionId = message.submissionId();
        String lockKey = "eval:" + submissionId;
        String token = processingGuard.tryLock(lockKey, LOCK_TTL);
        if (token == null) {
            log.info("同一提交正在评价，跳过重复投递: submissionId={}", submissionId);
            return;
        }
        try {
            evaluate(submissionId);
        } finally {
            processingGuard.unlock(lockKey, token);
        }
    }

    private void evaluate(long submissionId) {
        Submission submission = loadParsedSubmission(submissionId);
        if (submission == null || alreadyEvaluated(submissionId)) {
            return;
        }
        PipelineRun run = runPipeline(submissionId, submission);
        // 事务提交后的旁路副作用：失败仅告警，不重投已成功的评价消息
        try {
            realtimeNotifier.notifyEvaluation(submission, run.saved(),
                    EvaluationService.SOURCE_AI_INITIAL);
        } catch (RuntimeException e) {
            log.warn("评价结果推送失败(已落库，不重投): submissionId={} err={}",
                    submissionId, e.getMessage());
        }
        // 步骤6：留痕写冷桶（独立于事务——persistEvaluation 事务已提交，R2红线达成）
        try {
            traceRecorder.record(run.traceId(), run.template(), run.outcome(), run.promptDigest());
        } catch (RuntimeException e) {
            log.error("评价留痕失败(已落库，不重投): submissionId={} err={}",
                    submissionId, e.getMessage());
        }
    }

    /**
     * 单次评价管道的产物（落库后用于留痕）。
     *
     * @param traceId 本次评价链路追踪号
     * @param outcome 管道执行结果
     * @param template 使用的提示词模板
     * @param promptDigest 送入模型的提示词摘要
     * @param saved 落库后的评价结果
     */
    private record PipelineRun(String traceId, EvaluationOutcome outcome, PromptTemplate template,
                               String promptDigest, EvaluationResult saved) {
    }

    /** 读取提交并校验解析已 SUCCESS；不满足时记录原因并返回 null。 */
    private Submission loadParsedSubmission(long submissionId) {
        Submission submission = submissionMapper.selectById(submissionId);
        if (submission == null) {
            log.warn("评价消息对应提交不存在，跳过: submissionId={}", submissionId);
            return null;
        }
        // 解析未SUCCESS（含消息早于解析可见的极小窗口）：跳过，解析链补发可恢复
        if (!"SUCCESS".equals(submission.getParseStatus())
                || submission.getParsedTextKey() == null) {
            log.warn("评价消息对应提交解析未SUCCESS，跳过: submissionId={} parseStatus={}",
                    submissionId, submission.getParseStatus());
            return null;
        }
        return submission;
    }

    /** 幂等：仅 PENDING（首次/前次崩溃残留）可进入管道，其余状态跳过重复投递。 */
    private boolean alreadyEvaluated(long submissionId) {
        EvaluationResult existing = evaluationResultMapper.selectOne(
                new LambdaQueryWrapper<EvaluationResult>()
                        .eq(EvaluationResult::getSubmissionId, submissionId));
        if (existing != null && !"PENDING".equals(existing.getStatus())) {
            log.info("重复投递跳过（result已{}）: submissionId={}", existing.getStatus(), submissionId);
            return true;
        }
        return false;
    }

    /** 模板装配→LLM→校验→落库；前置失败收敛为 FAILED 落库，避免毒消息死循环。 */
    private PipelineRun runPipeline(long submissionId, Submission submission) {
        String traceId;
        String digest;
        EvaluationOutcome outcome;
        PromptTemplate template;
        try {
            template = evaluationService.loadTemplate();
            if (template == null) {
                // LLD §4.3步骤1失败处理：模板缺失→告警+FAILED（无LLM调用，traceId即时生成留痕）
                log.error("启用版prompt_template缺失(→FAILED 40003): submissionId={}", submissionId);
                outcome = EvaluationOutcome.failed("prompt_template缺失（enabled=1无行）");
                traceId = java.util.UUID.randomUUID().toString().replace("-", "");
                digest = "";
            } else {
                var cfg = evaluationService.loadLlmConfig();
                var prep = evaluationService.prepare(submission, template, cfg);
                traceId = prep.traceId();
                digest = evaluationService.digest(prep.promptText());
                log.info("评价开始: submissionId={} traceId={} promptLen={}",
                        submissionId, traceId, prep.promptText().length());
                outcome = evaluationService.runPipeline(prep);
            }
            // 事务双写（外部调用经代理保事务）；异常外抛→不requeue，留PENDING可恢复
            EvaluationResult saved = evaluationService.persistEvaluation(submissionId, traceId,
                    outcome, EvaluationService.SOURCE_AI_INITIAL);
            return new PipelineRun(traceId, outcome, template, digest, saved);
        } catch (RuntimeException e) {
            // 前置失败（llm_config缺失/文本读取失败等）：收敛FAILED落库（40003），不让毒消息死循环
            log.error("评价前置失败(→FAILED 40003): submissionId={} err={}", submissionId, e.getMessage());
            outcome = EvaluationOutcome.failed("前置失败: " + e.getMessage());
            traceId = java.util.UUID.randomUUID().toString().replace("-", "");
            EvaluationResult saved = evaluationService.persistEvaluation(submissionId, traceId,
                    outcome, EvaluationService.SOURCE_AI_INITIAL);
            return new PipelineRun(traceId, outcome, null, "", saved);
        }
    }
}
