<template>
  <PageShell :bare="embedded">
    <PageHeader v-if="!embedded" title="提交档案" subtitle="查看本人提交记录与评价结果">
      <el-button size="small" :loading="loading" @click="load">刷新</el-button>
    </PageHeader>

    <el-tabs v-model="activeTab" @tab-change="load">
      <el-tab-pane label="提交记录" name="records">
        <div class="return-actions"><el-button size="small" :loading="loading" @click="load">刷新</el-button></div>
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
            <el-button v-if="pendingReturns.has(row.id)" size="small" text disabled>
              打回处理中
            </el-button>
            <el-button v-else size="small" text type="warning" @click="requestReturn(row)">
              申请打回
            </el-button>
          </template>
        </el-table-column>
      </el-table>
        </DataTableShell>
      </el-tab-pane>
      <el-tab-pane label="申诉进度" name="appeals">
        <AppealProgressPanel v-if="activeTab === 'appeals'" />
      </el-tab-pane>
      <el-tab-pane label="打回进度" name="returns">
        <ErrorState v-if="error" :message="error" @retry="load" />
        <el-table v-else :data="returns" stripe empty-text="暂无打回申请">
          <el-table-column prop="taskTitle" label="任务" min-width="180" />
          <el-table-column prop="reason" label="申请原因" min-width="220" />
          <el-table-column label="状态" width="150">
            <template #default="{ row }">
              <el-tag :type="row.status === 'APPROVED' ? 'success' : row.status === 'REJECTED' ? 'danger' : 'warning'">
                {{ row.status === 'PENDING' ? '待教师处理' : row.status === 'REJECTED' ? '已拒绝' : row.consumedAt ? '已补交' : '已打回可补交' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="decisionReason" label="处理意见" min-width="180" />
          <el-table-column label="申请时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button v-if="row.status === 'APPROVED' && !row.consumedAt" type="primary" text
                @click="router.push('/tasks/' + row.taskId + '/submit')">补交作业</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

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
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { toast } from '@/utils/toast'
import { useRouter } from 'vue-router'
import { submissionApi, type SubmissionMine, type SubmissionReturnInfo } from '@/api/submission'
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
import SubmissionDetailDrawer from '@/components/business/SubmissionDetailDrawer.vue'
import EvaluationPreviewDialog from '@/components/business/EvaluationPreviewDialog.vue'
import AppealProgressPanel from '@/components/student/AppealProgressPanel.vue'
import ErrorState from '@/components/ui/ErrorState.vue'

withDefaults(defineProps<{ embedded?: boolean }>(), { embedded: false })

const router = useRouter()
const auth = useAuthStore()
const { downloadSubmission } = useSubmissionActions()

const activeTab = ref('records')
const returns = ref<SubmissionReturnInfo[]>([])
const pendingReturns = computed(() => new Set(returns.value.filter(row => row.status === 'PENDING').map(row => row.submissionId)))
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

async function requestReturn(row: SubmissionMine) {
  let reason: string
  try {
    const result = await ElMessageBox.prompt(
      '教师同意后旧提交、原件及关联评价会删除，并获得一次补交机会。',
      '申请教师打回',
      { inputType: 'textarea', inputValidator: v => Boolean(v?.trim() && v.trim().length <= 500) || '填写1至500字原因' }
    )
    reason = result.value.trim()
  } catch {
    return
  }
  try {
    await submissionApi.requestReturn(row.id, reason)
    toast.success('已提交打回申请，等待教师处理')
    await load()
    activeTab.value = 'returns'
  } catch {
    // 拦截器统一提示
  }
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
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const [result, history] = await Promise.all([submissionApi.mine(page.value, size), submissionApi.returns()])
    returns.value = history
    rows.value = result.records
    total.value = result.total
  } catch (e) {
    error.value = apiErrorMessage(e, '网络或服务暂时不可用，请稍后重试')
  } finally {
    loading.value = false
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
  if (event.type === 'notification.created') {
    void load()
    return
  }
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
})
onBeforeUnmount(unsubscribeRealtime)
</script>

<style scoped>
.return-actions { display: flex; justify-content: flex-end; margin: 0 0 8px; }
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
