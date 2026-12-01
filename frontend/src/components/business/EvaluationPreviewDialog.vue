<template>
  <!-- 评价结果预览：总分 + 雷达 + 建议；复核申请限 500 字 -->
  <el-dialog
    :model-value="modelValue"
    :title="`评价结果 · ${title || '当前提交'}`"
    width="min(760px, 94vw)"
    destroy-on-close
    class="eval-dialog"
    @update:model-value="(visible: boolean) => emit('update:modelValue', visible)"
  >
    <AppSkeleton v-if="loading" :rows="3" :row-height="64" />
    <ErrorState v-else-if="error" title="评价加载失败" :message="error" :retryable="false" />
    <template v-else-if="evaluation">
      <div class="eval-band">
        <ScoreDisplay :score="evaluation.totalScore" />
        <StatusTag :status="evaluation.status" />
        <span class="dim">
          版本 v{{ evaluation.currentVersionNo }} · {{ formatDateTime(evaluation.updateTime) }}
        </span>
        <span v-if="evaluation.reviewerName" class="dim">
          复核教师：{{ evaluation.reviewerName }}
        </span>
        <span v-else-if="evaluation.aiModel" class="dim">AI 模型：{{ evaluation.aiModel }}</span>
      </div>
      <DimensionRadar v-if="evaluation.metricScores" :scores="metricRecord" :size="240" class="eval-radar" />
      <SuggestionList v-if="evaluation.aiComment" :comment="evaluation.aiComment" class="eval-comment" />
    </template>
    <el-empty v-else description="暂无评价结果" />

    <template #footer>
      <el-tag v-if="evaluation?.appealStatus === 'PENDING'" type="warning" class="appeal-state">
        复核申请处理中
      </el-tag>
      <el-tag v-else-if="evaluation?.appealStatus === 'RESOLVED'" type="success" class="appeal-state">
        复核申请已处理
      </el-tag>
      <el-button v-if="canAppeal" type="warning" plain @click="appeal">申请复核</el-button>
      <el-button v-if="evaluation" type="success" plain @click="openReport">
        在新窗口查看完整报告 ↗
      </el-button>
      <el-button @click="close">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import { evaluationApi, type EvaluationVO } from '@/api/evaluation'
import { useSubmissionActions } from '@/composables/useSubmissionActions'
import { toMetricRecord } from '@/utils/metric'
import { apiErrorMessage } from '@/utils/error'
import { openWindow } from '@/utils/window'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import ScoreDisplay from '@/components/ui/ScoreDisplay.vue'
import StatusTag from '@/components/ui/StatusTag.vue'
import DimensionRadar from '@/components/ui/DimensionRadar.vue'
import SuggestionList from '@/components/ui/SuggestionList.vue'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    evaluationId: number | null
    title?: string
    refreshToken?: number
  }>(),
  { evaluationId: null, title: '', refreshToken: 0 }
)
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  changed: []
}>()

const { appealEvaluation } = useSubmissionActions()
const loading = ref(false)
const error = ref<string | null>(null)
const evaluation = ref<EvaluationVO | null>(null)

const metricRecord = computed(() => toMetricRecord(evaluation.value?.metricScores))
const canAppeal = computed(
  () => evaluation.value?.status === 'REVIEWED' && !evaluation.value?.appealStatus
)

async function load(): Promise<void> {
  if (!props.evaluationId) return
  loading.value = true
  error.value = null
  try {
    evaluation.value = await evaluationApi.detail(props.evaluationId)
  } catch (e) {
    evaluation.value = null
    error.value = apiErrorMessage(e, '评价结果加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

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
  if (result) {
    emit('changed')
    await load()
  }
}

function openReport(): void {
  if (!evaluation.value) return
  openWindow(`/evaluations/${evaluation.value.id}`)
}

function close(): void {
  emit('update:modelValue', false)
}

watch(
  () => [props.modelValue, props.evaluationId, props.refreshToken] as const,
  ([visible, id]) => {
    if (visible && id) void load()
  },
  { immediate: true }
)
</script>

<style scoped>
.eval-band {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 10px;
  flex-wrap: wrap;
}
.eval-radar {
  margin: 10px auto 0;
}
.eval-comment {
  margin-top: 10px;
}
.appeal-state {
  margin-right: 8px;
}
.dim {
  font-size: 12px;
  color: var(--aies-ink3);
}
</style>
