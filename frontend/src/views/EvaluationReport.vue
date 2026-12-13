<template>
  <PageShell :width="860">
    <PageHeader title="评价报告" subtitle="查看本次作业的评分、评语与历史版本">
      <BackButton />
      <el-button size="small" :loading="loading" @click="load">刷新</el-button>
    </PageHeader>

    <ScrollArea max-height="calc(100vh - 220px)" padded>
      <AppSkeleton v-if="loading && !evaluation" :rows="3" :row-height="80" />
      <ErrorState
        v-else-if="error"
        :title="forbidden ? '无权查看该评价' : undefined"
        :message="error"
        :retryable="!forbidden"
        @retry="load"
      />

      <template v-else-if="evaluation">
        <!-- PENDING：评价进行中（10s 轮询，LLD §4.3 步骤7 学生端刷新口径） -->
        <EmptyState
          v-if="evaluation.status === 'PENDING'"
          description="AI 正在评阅作业，页面每 10 秒自动刷新"
        />

        <!-- FAILED：40003 重试耗尽（UC-24 教师人工评分旁路 E-06） -->
        <ErrorState
          v-else-if="evaluation.status === 'FAILED'"
          title="AI 评价未完成"
          message="本次 AI 评价未能生成有效结果，教师可以在评价与复核中手动评分。"
          :retryable="false"
        />

        <!-- AI_DONE / REVIEWED：报告主体 -->
        <template v-else>
          <section class="score-band">
            <div class="total-block">
              <ScoreDisplay :score="evaluation.totalScore" />
              <span class="total-label">总分（100分制）</span>
            </div>
            <div class="radar-block">
              <DimensionRadar :scores="metricRecord" :size="280" />
              <span class="radar-label">各指标得分（满分 100）</span>
            </div>
          </section>

          <section class="section">
            <h3>AI 评语</h3>
            <SuggestionList :comment="evaluation.aiComment" />
          </section>

          <el-descriptions :column="3" border class="meta">
            <el-descriptions-item label="评价状态"
              ><StatusTag :status="evaluation.status"
            /></el-descriptions-item>
            <el-descriptions-item label="生效版本">v{{ evaluation.currentVersionNo }}</el-descriptions-item>
            <el-descriptions-item label="更新时间">{{
              formatDateTime(evaluation.updateTime)
            }}</el-descriptions-item>
            <el-descriptions-item label="申诉状态">
              <el-tag v-if="evaluation.appealStatus === 'PENDING'" type="warning">处理中</el-tag>
              <el-tag v-else-if="evaluation.appealStatus === 'RESOLVED'" type="success">已处理</el-tag>
              <span v-else class="dim">—</span>
            </el-descriptions-item>
          </el-descriptions>

          <div class="foot-actions">
            <ReportDownloadButton :submission-id="evaluation.submissionId" />
            <el-button v-if="canAppeal" type="warning" plain @click="appeal">申请复核</el-button>
            <span class="dim">教师复核后可在此查看最新结果与历史版本</span>
          </div>

          <!-- 评价进度：提交 → AI 评价 → 教师复核 → 申诉 -->
          <section class="section">
            <h3>评价进度</h3>
            <el-timeline>
              <el-timeline-item
                v-for="step in progressSteps"
                :key="step.label"
                :timestamp="step.time"
                :type="step.type"
              >
                {{ step.label }}
              </el-timeline-item>
            </el-timeline>
          </section>

          <!-- 历史版本链（E-04/E-05）：权限矩阵授予 evaluation:history:view 的角色可见 -->
          <EvaluationHistoryPanel v-if="canViewHistory" :evaluation-id="Number(route.params.id)" />

          <!-- 相似任务推荐：学生=同班其他已发布任务，教师=我发布的其他任务（无推荐整块隐藏） -->
          <RecommendList
            v-if="evaluation.taskId"
            scene="task_detail"
            :object-id="evaluation.taskId"
            title="相似任务"
            :limit="5"
          />
        </template>
      </template>
    </ScrollArea>
  </PageShell>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { evaluationApi, type EvaluationVO } from '@/api/evaluation'
import { useSubmissionActions } from '@/composables/useSubmissionActions'
import { toMetricRecord } from '@/utils/metric'
import { apiErrorMessage, isForbidden } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import { onRealtimeEvent } from '@/utils/realtime'
import { useAuthStore } from '@/stores/auth'
import PageShell from '@/components/ui/PageShell.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import BackButton from '@/components/ui/BackButton.vue'
import ScoreDisplay from '@/components/ui/ScoreDisplay.vue'
import DimensionRadar from '@/components/ui/DimensionRadar.vue'
import SuggestionList from '@/components/ui/SuggestionList.vue'
import StatusTag from '@/components/ui/StatusTag.vue'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ScrollArea from '@/components/ui/ScrollArea.vue'
import ReportDownloadButton from '@/components/business/ReportDownloadButton.vue'
import EvaluationHistoryPanel from '@/components/business/EvaluationHistoryPanel.vue'
import RecommendList from '@/components/ui/RecommendList.vue'

const route = useRoute()
const auth = useAuthStore()
const { appealEvaluation } = useSubmissionActions()
const loading = ref(false)
const error = ref<string | null>(null)
const forbidden = ref(false)
const evaluation = ref<EvaluationVO | null>(null)
let timer: number | undefined

/* 历史版本区按权限矩阵显隐（学生角色未授予 evaluation:history:view，见 D-36） */
const canViewHistory = computed(() => (auth.me?.permissions ?? []).includes('evaluation:history:view'))

const metricRecord = computed(() => toMetricRecord(evaluation.value?.metricScores))

const canAppeal = computed(
  () => evaluation.value?.status === 'REVIEWED' && !evaluation.value?.appealStatus
)

/** 进度时间线：状态机四态 + 申诉两态（时间统一取当前生效记录更新时间） */
const progressSteps = computed(() => {
  const current = evaluation.value
  if (!current) return []
  const time = formatDateTime(current.updateTime)
  const steps: {
    label: string
    time: string
    type: 'primary' | 'success' | 'warning' | 'danger' | 'info'
  }[] = [{ label: '提交作业', time: '', type: 'primary' }]
  if (current.status === 'PENDING') {
    steps.push({ label: 'AI 评价进行中', time, type: 'warning' })
  } else if (current.status === 'FAILED') {
    steps.push({ label: 'AI 评价失败（教师可手动评分）', time, type: 'danger' })
  } else {
    steps.push({ label: 'AI 评价完成', time, type: 'primary' })
  }
  if (current.status === 'REVIEWED') {
    steps.push({ label: '教师复核完成', time, type: 'success' })
  }
  if (current.appealStatus === 'PENDING') {
    steps.push({ label: '复核申请处理中', time, type: 'warning' })
  } else if (current.appealStatus === 'RESOLVED') {
    steps.push({ label: '复核申请已处理', time, type: 'success' })
  }
  return steps
})

async function appeal(): Promise<void> {
  if (!evaluation.value) return
  let reason = ''
  try {
    const result = await ElMessageBox.prompt(
      '请说明对本次评价不服的原因，学校将随机改派另一位教师复评。',
      '申请复核',
      {
        confirmButtonText: '提交申诉',
        cancelButtonText: '取消',
        inputType: 'textarea',
        inputPlaceholder: '请填写申诉理由（不超过500字）',
        inputValidator: (value) => {
          const text = (value ?? '').trim()
          if (!text) return '请填写申诉理由'
          if (text.length > 500) return '申诉理由不能超过 500 字'
          return true
        }
      }
    )
    reason = result.value
  } catch {
    return
  }
  const result = await appealEvaluation(evaluation.value.id, reason)
  if (result) await load()
}

async function load() {
  loading.value = true
  error.value = null
  try {
    evaluation.value = await evaluationApi.detail(Number(route.params.id))
    // PENDING → 10s 轮询；AI_DONE/REVIEWED/FAILED 停止轮询
    if (evaluation.value.status === 'PENDING') {
      if (timer === undefined) timer = window.setInterval(load, 10000)
    } else if (timer !== undefined) {
      window.clearInterval(timer)
      timer = undefined
    }
  } catch (e) {
    forbidden.value = isForbidden(e)
    error.value = forbidden.value
      ? '该评价不属于当前账号的可见范围，请从任务/提交列表进入自己的评价。'
      : apiErrorMessage(e, '网络或服务暂时不可用，请稍后重试')
  } finally {
    loading.value = false
  }
}
const unsubscribeRealtime = onRealtimeEvent((event) => {
  if (event.type !== 'evaluation.updated') return
  const data = (event.data ?? {}) as { evaluationId?: number }
  if (data.evaluationId === Number(route.params.id)) {
    void load()
  }
})

onMounted(load)
onBeforeUnmount(() => {
  unsubscribeRealtime()
  if (timer !== undefined) window.clearInterval(timer)
})
</script>

<style scoped>
.score-band {
  display: flex;
  gap: var(--aies-gap-lg);
  align-items: center;
  justify-content: space-around;
  background: var(--aies-surface);
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  box-shadow: var(--aies-shadow);
  padding: var(--aies-gap-lg);
  flex-wrap: wrap;
}
.total-block,
.radar-block {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}
.total-label,
.radar-label {
  font-size: 12.5px;
  color: var(--aies-ink3);
}
.section {
  margin-top: var(--aies-gap-lg);
}
.section h3 {
  font-size: 15px;
  color: var(--aies-ink);
  margin: 0 0 10px;
}
.meta {
  margin-top: var(--aies-gap-lg);
  --el-card-border-radius: var(--aies-radius-lg);
}
.foot-actions {
  margin-top: var(--aies-gap-lg);
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}
.dim {
  font-size: 12px;
  color: var(--aies-ink3);
}
</style>
