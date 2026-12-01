<template>
  <PageShell :bare="embedded">
    <PageHeader v-if="!embedded" title="提交档案" subtitle="查看本人提交记录与评价结果">
      <el-button size="small" :loading="loading" @click="load">刷新</el-button>
    </PageHeader>

    <ChartPanel
      v-if="trendPoints.length >= 2"
      title="成绩趋势"
      hint="按任务提交时间排列，仅统计已出分任务"
      class="trend-panel"
    >
      <ScoreTrend :points="trendPoints" />
    </ChartPanel>

    <DataTableShell
      :loading="loading"
      :error="error"
      :rows="rows"
      :total="total"
      :page="page"
      :page-size="size"
      empty-text="还没有提交记录——去任务列表交第一份作业"
      empty-action-text="去我的任务"
      @retry="load"
      @page-change="(p) => ((page = p), load())"
      @empty-action="router.push('/tasks')"
    >
      <el-table :data="rows" stripe>
        <el-table-column label="文件" min-width="220">
          <template #default="{ row }">
            <FileLink
              :name="row.fileName"
              :size="row.fileSize"
              @download="downloadSubmission(row.id, row.fileName)"
            />
          </template>
        </el-table-column>
        <el-table-column label="版本" width="80">
          <template #default="{ row }">
            <span class="mono">v{{ row.versionNo }}</span>
          </template>
        </el-table-column>
        <el-table-column label="文件处理" width="110">
          <template #default="{ row }"><StatusTag :status="row.parseStatus" /></template>
        </el-table-column>
        <el-table-column label="评分状态" width="110">
          <template #default="{ row }"><StatusTag :status="row.evaluationStatus" /></template>
        </el-table-column>
        <el-table-column label="得分" width="90">
          <template #default="{ row }">
            <span v-if="row.totalScore != null" class="score">{{ row.totalScore }}</span>
            <span v-else class="dim">—</span>
          </template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="270" fixed="right">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click="openDetail(row.id)">详情</el-button>
            <el-button
              size="small"
              text
              type="success"
              :disabled="!row.evaluationId"
              @click="openEvaluation(row)"
            >
              查看评价
            </el-button>
            <el-button
              v-if="canCancel(row)"
              size="small"
              text
              type="danger"
              @click="cancelSubmission(row, load)"
            >
              取消提交
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </DataTableShell>

    <SubmissionDetailDrawer v-model="drawer" :submission-id="detailId" />
    <EvaluationPreviewDialog
      v-model="evalDialog"
      :evaluation-id="evalId"
      :title="evalTitle"
      :refresh-token="evalRefresh"
      @changed="onEvaluationChanged"
    />
  </PageShell>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { submissionApi, type SubmissionMine } from '@/api/submission'
import { useAuthStore } from '@/stores/auth'
import { useSubmissionActions } from '@/composables/useSubmissionActions'
import { onRealtimeEvent } from '@/utils/realtime'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import PageShell from '@/components/ui/PageShell.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import DataTableShell from '@/components/ui/DataTableShell.vue'
import StatusTag from '@/components/ui/StatusTag.vue'
import FileLink from '@/components/ui/FileLink.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'
import SubmissionDetailDrawer from '@/components/business/SubmissionDetailDrawer.vue'
import EvaluationPreviewDialog from '@/components/business/EvaluationPreviewDialog.vue'
import ScoreTrend from '@/components/business/ScoreTrend.vue'

withDefaults(defineProps<{ embedded?: boolean }>(), { embedded: false })

const router = useRouter()
const auth = useAuthStore()
const { cancelSubmission, downloadSubmission } = useSubmissionActions()

const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<SubmissionMine[]>([])
const page = ref(1)
const size = 20
const total = ref(0)

const drawer = ref(false)
const detailId = ref<number | null>(null)
const evalDialog = ref(false)
const evalTitle = ref('')
const evalId = ref<number | null>(null)
const evalRefresh = ref(0)
const trendPoints = ref<{ label: string; score: number }[]>([])

function canCancel(row: SubmissionMine): boolean {
  return (
    !row.evaluationId ||
    row.evaluationStatus === 'PENDING' ||
    row.evaluationStatus === 'FAILED'
  )
}

function openDetail(id: number): void {
  detailId.value = id
  drawer.value = true
}

function openEvaluation(row: SubmissionMine): void {
  if (!row.evaluationId) return
  evalTitle.value = row.fileName
  evalId.value = row.evaluationId
  evalDialog.value = true
}

function onEvaluationChanged(): void {
  void load()
  void loadTrend()
}

function monthDay(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const result = await submissionApi.mine(page.value, size)
    rows.value = result.records
    total.value = result.total
  } catch (e) {
    error.value = apiErrorMessage(e, '网络或服务暂时不可用，请稍后重试')
  } finally {
    loading.value = false
  }
}

/** 成绩趋势：取每任务最新版本且已出分的记录，按提交时间升序 */
async function loadTrend(): Promise<void> {
  try {
    const result = await submissionApi.mine(1, 100)
    const latestByTask = new Map<number, SubmissionMine>()
    for (const record of result.records) {
      if (!latestByTask.has(record.taskId)) latestByTask.set(record.taskId, record)
    }
    const points = [...latestByTask.values()]
      .filter((record) => record.totalScore != null)
      .sort((a, b) => new Date(a.createTime).getTime() - new Date(b.createTime).getTime())
      .map((record) => ({ label: monthDay(record.createTime), score: Number(record.totalScore) }))
    trendPoints.value = points.length >= 2 ? points : []
  } catch {
    trendPoints.value = []
  }
}

/** 实时事件：命中当前页行时只刷新该行，未命中才整页兜底 */
async function refreshRow(
  row: SubmissionMine,
  data: { totalScore?: number | null }
): Promise<void> {
  try {
    const detail = await submissionApi.detail(row.id)
    row.parseStatus = detail.parseStatus
    row.evaluationStatus = detail.evaluationStatus
    row.evaluationId = detail.evaluationId
    if (data.totalScore != null) row.totalScore = Number(data.totalScore)
  } catch {
    await load()
  }
}

const unsubscribeRealtime = onRealtimeEvent((event) => {
  if (event.type !== 'evaluation.updated') return
  const data = (event.data ?? {}) as {
    studentId?: number
    evaluationId?: number
    submissionId?: number
    status?: string
    totalScore?: number | null
  }
  if (data.studentId !== auth.me?.id) return
  if (evalId.value && data.evaluationId === evalId.value) evalRefresh.value += 1
  if (data.status === 'AI_DONE' || data.status === 'REVIEWED') void loadTrend()
  const row = data.submissionId
    ? rows.value.find((item) => item.id === data.submissionId)
    : undefined
  if (row) {
    void refreshRow(row, data)
  } else {
    void load()
  }
})

onMounted(() => {
  void load()
  void loadTrend()
})
onBeforeUnmount(unsubscribeRealtime)
</script>

<style scoped>
.trend-panel {
  margin-bottom: var(--aies-gap);
}
.mono {
  font-family: var(--aies-mono, monospace);
}
.score {
  font-family: var(--aies-mono, monospace);
  font-weight: 600;
  color: var(--aies-brand);
}
.dim {
  font-size: 12px;
  color: var(--aies-ink3);
}
</style>
