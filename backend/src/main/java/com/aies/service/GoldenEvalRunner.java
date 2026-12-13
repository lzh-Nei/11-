package com.aies.service;

import com.aies.entity.GoldenDataset;
import com.aies.entity.LlmConfig;
import com.aies.entity.PromptTemplate;
import com.aies.entity.TaskMetric;
import com.aies.mapper.GoldenDatasetMapper;
import com.aies.mapper.TaskMetricMapper;
import com.aies.model.EvaluationOutcome;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 黄金集送评回放工具（WP-2025-W7-C2 任务3：验收口径载体；W8 NFR-03正式回归的基线预演）。
 *
 * <p>触发：{@code java -jar aies-server-1.0.0.jar --eval.replay=true}
 * （容器内离线执行，与 {@link ParseReplayRunner} 同风格）。</p>
 *
 * <p>口径：对 golden_dataset active=1 样本逐个走与评价管道完全相同的链路
 * （模板/llm_config/指标权重/文本/PromptAssembler/重试/Schema校验——复用
 * {@link EvaluationService#runPipeline}），AI总分 vs 教师标注总分按
 * |AI-教师|≤总分×5% 判一致（golden_dataset.last_consistency 注释口径），
 * 逐样本回写 last_consistency（一致=1.000/不一致=0.000）。
 * 逐行输出偏差分布表（验收物+答辩素材），退出码：12/12评分成功→0（判"评分成功"
 * 不判一致率——一致率≥70%属W8 NFR-03正式回归目标，本表仅基线预演）。</p>
 *
 * <p>指标权重来源：task_metric 全表按指标名匹配（黄金集三指标与任务2指标集同名
 * ——教师标注结构即按任务指标集生成）；黄金样本不关联 submission/evaluation
 * 业务表（W7-C1"黄金回放不污染数据"既定口径）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "eval.replay", havingValue = "true")
public class GoldenEvalRunner implements CommandLineRunner {

    /** 一致判定阈值：|AI-教师| ≤ 教师总分×5%（golden_dataset.last_consistency 注释口径） */
    private static final BigDecimal CONSISTENCY_THRESHOLD_RATIO = new BigDecimal("0.05");

    private final GoldenDatasetMapper goldenDatasetMapper;
    private final TaskMetricMapper taskMetricMapper;
    private final FileStorage fileStorage;
    private final ParseService parseService;
    private final EvaluationService evaluationService;
    private final PromptAssembler promptAssembler;
    private final TraceRecorder traceRecorder;
    private final ObjectMapper objectMapper;
    private final ConfigurableApplicationContext applicationContext;

    @Override
    public void run(String... args) throws Exception {
        List<GoldenDataset> samples = goldenDatasetMapper.selectList(
                new LambdaQueryWrapper<GoldenDataset>().eq(GoldenDataset::getActive, 1));
        log.info("=== 黄金集送评开始: {} 个active样本 ===", samples.size());

        PromptTemplate template = evaluationService.loadTemplate();
        if (template == null) {
            log.error("启用版prompt_template缺失，送评中止");
            System.exit(1);
            return;
        }
        LlmConfig cfg = evaluationService.loadLlmConfig();
        Map<String, BigDecimal> nameWeight = loadMetricWeights();

        List<String> tableRows = evaluateRound(samples, template, cfg, nameWeight);
        retryFailed(samples, tableRows, template, cfg, nameWeight);

        int evaluated = countRows(tableRows, false);
        int consistent = countRows(tableRows, true);
        log.info("=== 黄金集偏差分布表（逐样本 |AI-教师| vs 教师总分×5%）===");
        log.info("样本            | 教师总分 | AI总分 | |Δ|   | 阈值  | 指标偏差                    | 判定   | 重试 | 耗时");
        tableRows.forEach(log::info);
        log.info("=== 送评汇总: {}/{} 评分成功; 一致率 {}/{}（W8 NFR-03正式回归目标≥70%）===",
                evaluated, samples.size(), consistent, samples.size());

        System.exit(evaluated == samples.size() && !samples.isEmpty() ? 0 : 1);
    }

    /**
     * 单样本指标集与权重计划；权重缺失时带回 SKIP 行。
     *
     * @param metrics 送评用指标（键序同教师标注）
     * @param caps 指标权重表
     * @param skipRow 非空表示该样本需跳过并直接输出此行
     */
    private record MetricsPlan(List<TaskMetric> metrics, Map<String, BigDecimal> caps, String skipRow) {
    }

    /** 双线程送评（本机多核并行，OLLAMA_NUM_PARALLEL=2双槽GPU推理承接）：
     * evaluateOne样本间无共享可变状态（模板/cfg/权重表只读；llmClient Semaphore(2)
     * 恰好匹配双线程），逐样本按提交顺序回收结果行，输出顺序与串行版一致。 */
    private List<String> evaluateRound(List<GoldenDataset> samples, PromptTemplate template,
                                       LlmConfig cfg, Map<String, BigDecimal> nameWeight)
            throws Exception {
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            List<java.util.concurrent.Future<String>> futures = new ArrayList<>();
            for (GoldenDataset sample : samples) {
                futures.add(pool.submit(() -> evaluateOne(sample, template, cfg, nameWeight)));
            }
            List<String> tableRows = new ArrayList<>();
            for (java.util.concurrent.Future<String> future : futures) {
                tableRows.add(future.get());
            }
            return tableRows;
        } finally {
            pool.shutdown();
        }
    }

    /** 失败样本自动重试一轮（W10-C2顺手项：GPU双槽并发负载超时漂移，失败样本逐轮随机漂移，
     * 重跑自愈+幂等回写安全——消除人工干预；仅重试FAILED行，SKIP为配置性跳过不重试）。 */
    private void retryFailed(List<GoldenDataset> samples, List<String> tableRows,
                             PromptTemplate template, LlmConfig cfg,
                             Map<String, BigDecimal> nameWeight) throws Exception {
        List<Integer> failedIdx = new ArrayList<>();
        for (int i = 0; i < tableRows.size(); i++) {
            if (tableRows.get(i).contains("FAILED")) {
                failedIdx.add(i);
            }
        }
        if (failedIdx.isEmpty()) {
            return;
        }
        log.warn("第一轮失败{}个样本，自动重试一轮（GPU负载漂移自愈）: {}",
                failedIdx.size(), failedIdx.stream()
                        .map(i -> sampleLabel(samples.get(i)))
                        .toList());
        java.util.concurrent.ExecutorService retryPool =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            List<java.util.concurrent.Future<String>> retryFutures = new ArrayList<>();
            for (int idx : failedIdx) {
                GoldenDataset retrySample = samples.get(idx);
                retryFutures.add(retryPool.submit(
                        () -> evaluateOne(retrySample, template, cfg, nameWeight)));
            }
            for (int j = 0; j < failedIdx.size(); j++) {
                tableRows.set(failedIdx.get(j), retryFutures.get(j).get());
            }
        } finally {
            retryPool.shutdown();
        }
    }

    /** 统计口径：成功行=无FAILED/SKIP标记；onlyConsistent 时只数判定为"一致"的行。 */
    private int countRows(List<String> tableRows, boolean onlyConsistent) {
        int count = 0;
        for (String row : tableRows) {
            if (row.contains("FAILED") || row.contains("SKIP")) {
                continue;
            }
            if (!onlyConsistent || row.contains("一致")) {
                count++;
            }
        }
        return count;
    }

    private String sampleLabel(GoldenDataset sample) {
        String key = sample.getSampleFileKey();
        return key.substring(key.lastIndexOf('/') + 1);
    }

    /** 单样本送评：提取→组装→管道→比对→回写last_consistency；返回表格行 */
    private String evaluateOne(GoldenDataset sample, PromptTemplate template, LlmConfig cfg,
                               Map<String, BigDecimal> nameWeight) {
        String label = sampleLabel(sample);
        String traceId = java.util.UUID.randomUUID().toString().replace("-", "");
        try {
            // 指标集=教师标注键序（保序），权重=task_metric同名匹配（缺权重→跳过该样本防误判）
            Map<String, BigDecimal> teacherMetrics = objectMapper.readValue(
                    sample.getTeacherMetrics(),
                    new TypeReference<LinkedHashMap<String, BigDecimal>>() {
                    });
            MetricsPlan plan = planMetrics(label, teacherMetrics, nameWeight);
            if (plan.skipRow() != null) {
                return plan.skipRow();
            }

            String text = extractText(sample.getSampleFileKey());
            // Prompt组装与评价管道同源（PromptAssembler，防两套组装逻辑漂移）
            var assembled = promptAssembler.assemble(template.getContent(), plan.metrics(), text);
            EvaluationService.PreparedEvaluation prep = new EvaluationService.PreparedEvaluation(
                    -sample.getId(), template, cfg, assembled.text(), Map.copyOf(plan.caps()), traceId);

            EvaluationOutcome outcome = evaluationService.runPipeline(prep);
            // 留痕冷桶（送评同样留痕，规范§六；失败不阻塞）
            traceRecorder.record(traceId, template, outcome, evaluationService.digest(assembled.text()));

            if (!outcome.success()) {
                goldenDatasetMapper.updateById(withConsistency(sample, null));
                return String.format("%-14s | %-7s | FAILED：%.80s",
                        label, sample.getTeacherTotal(), outcome.failReason());
            }
            return compareRow(sample, label, teacherMetrics, outcome);
        } catch (Exception e) {
            log.error("送评异常: {} err={}", label, e.getMessage(), e);
            return String.format("%-14s | %-7s | FAILED：%s",
                    label, sample.getTeacherTotal(), e.getMessage());
        }
    }

    /** 指标集=教师标注键序（保序），权重=task_metric同名匹配（缺权重→SKIP防误判）。 */
    private MetricsPlan planMetrics(String label, Map<String, BigDecimal> teacherMetrics,
                                    Map<String, BigDecimal> nameWeight) {
        List<TaskMetric> metrics = new ArrayList<>();
        Map<String, BigDecimal> caps = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> entry : teacherMetrics.entrySet()) {
            BigDecimal weight = nameWeight.get(entry.getKey());
            if (weight == null) {
                log.error("指标权重缺失(检查task_metric种子): {} | {}", label, entry.getKey());
                return new MetricsPlan(List.of(), Map.of(),
                        String.format("%-14s | %-7s | SKIP：指标权重缺失(%s)",
                                label, "-", entry.getKey()));
            }
            TaskMetric metric = new TaskMetric();
            metric.setMetricName(entry.getKey());
            metric.setWeight(weight);
            metrics.add(metric);
            caps.put(entry.getKey(), weight);
        }
        return new MetricsPlan(metrics, caps, null);
    }

    private String extractText(String key) throws Exception {
        try (InputStream in = fileStorage.openStream(key)) {
            return key.endsWith(".pdf")
                    ? parseService.extractPdf(in)
                    : parseService.extractDocx(in);
        }
    }

    /** 一致性比对：|AI-教师| ≤ 教师总分×5%，并回写 last_consistency。 */
    private String compareRow(GoldenDataset sample, String label,
                              Map<String, BigDecimal> teacherMetrics, EvaluationOutcome outcome)
            throws Exception {
        BigDecimal teacherTotal = sample.getTeacherTotal();
        BigDecimal aiTotal = outcome.totalScore();
        BigDecimal deviation = aiTotal.subtract(teacherTotal).abs();
        BigDecimal threshold = teacherTotal.multiply(CONSISTENCY_THRESHOLD_RATIO)
                .setScale(2, RoundingMode.HALF_UP);
        boolean isConsistent = deviation.compareTo(threshold) <= 0;
        String metricDev = metricDeviation(teacherMetrics, outcome.metricScoresJson());

        goldenDatasetMapper.updateById(withConsistency(sample,
                isConsistent ? BigDecimal.ONE : BigDecimal.ZERO));
        return String.format("%-14s | %-7s | %-6s | %-5s | %-5s | %-26s | %-5s | %-3d  | %dms",
                label,
                teacherTotal.stripTrailingZeros().toPlainString(),
                aiTotal.stripTrailingZeros().toPlainString(),
                deviation.stripTrailingZeros().toPlainString(),
                threshold.stripTrailingZeros().toPlainString(),
                metricDev,
                isConsistent ? "一致" : "偏差",
                outcome.retryCount(),
                outcome.elapsedMs());
    }

    /** 逐指标偏差（教师分→AI分）拼接为表格单元。 */
    private String metricDeviation(Map<String, BigDecimal> teacherMetrics, String aiJson)
            throws Exception {
        Map<String, BigDecimal> aiMetrics = objectMapper.readValue(
                aiJson, new TypeReference<LinkedHashMap<String, BigDecimal>>() {
                });
        StringBuilder metricDev = new StringBuilder();
        for (Map.Entry<String, BigDecimal> entry : teacherMetrics.entrySet()) {
            BigDecimal aiScore = aiMetrics.getOrDefault(entry.getKey(), BigDecimal.ZERO);
            BigDecimal d = aiScore.subtract(entry.getValue()).abs();
            if (metricDev.length() > 0) {
                metricDev.append(" ");
            }
            metricDev.append(entry.getKey()).append(":Δ")
                    .append(d.stripTrailingZeros().toPlainString());
        }
        return metricDev.toString();
    }

    /** name→weight 全表映射（黄金三指标与任务指标集同名；同名异权取首个——dev库指标名唯一） */
    private Map<String, BigDecimal> loadMetricWeights() {
        Map<String, BigDecimal> map = new LinkedHashMap<>();
        for (TaskMetric metric : taskMetricMapper.selectList(null)) {
            map.putIfAbsent(metric.getMetricName(), metric.getWeight());
        }
        return map;
    }

    /** 回写last_consistency（1.000/0.000；评分失败置null表示本轮无有效回归值） */
    private GoldenDataset withConsistency(GoldenDataset sample, BigDecimal consistency) {
        GoldenDataset update = new GoldenDataset();
        update.setId(sample.getId());
        update.setLastConsistency(consistency == null ? null
                : consistency.setScale(3, RoundingMode.HALF_UP));
        return update;
    }
}
