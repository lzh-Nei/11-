<template>
  <!-- 待办任务（学生）：仅未提交任务，按截止时间排序并高亮逾期/临期 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>待办任务</h3>
        <p>只显示尚未提交的任务，按截止时间由近到远排列，逾期与 72 小时内截止会高亮</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="没有待提交任务——已发布任务全部完成提交"
      action-text="去任务中心"
      @action="router.push('/tasks')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="待提交任务" :value="rows.length" unit="个" />
        <StatCard label="72 小时内截止" :value="urgent.length" unit="个" />
        <StatCard label="已逾期" :value="overdue.length" unit="个" />
        <StatCard label="最近截止" :value="nearestText" />
      </div>

      <ChartPanel title="待办清单" hint="按截止时间由近到远">
        <el-table :data="rows" stripe size="small">
          <el-table-column prop="title" label="任务" min-width="200" />
          <el-table-column label="班级" width="130">
            <template #default="{ row }">{{ row.className ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="截止时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.deadline) }}</template>
          </el-table-column>
          <el-table-column label="剩余时间" width="130">
            <template #default="{ row }">
              <span :class="urgencyOf(row) === 'overdue' ? 'down' : urgencyOf(row) === 'urgent' ? 'warn' : ''">
                {{ remainingText(row.deadline) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="紧急度" width="100">
            <template #default="{ row }">
              <el-tag :type="tagType(row)" size="small">{{ urgencyLabel(row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="评分指标" width="90">
            <template #default="{ row }">{{ row.metrics.length }} 项</template>
          </el-table-column>
          <el-table-column label="操作" width="100">
            <template #default="{ row }">
              <el-button size="small" text type="primary" @click="router.push(`/tasks/${row.id}/submit`)">
                去提交
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { taskApi, type TaskInfo } from '@/api/task'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const URGENT_MS = 72 * 3600 * 1000

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TaskInfo[]>([])

function urgencyOf(task: TaskInfo): 'overdue' | 'urgent' | 'normal' {
  const diff = new Date(task.deadline).getTime() - Date.now()
  if (diff < 0) return 'overdue'
  if (diff <= URGENT_MS) return 'urgent'
  return 'normal'
}
function urgencyLabel(task: TaskInfo): string {
  const value = urgencyOf(task)
  if (value === 'overdue') return '已逾期'
  if (value === 'urgent') return '即将截止'
  return '时间充足'
}
function tagType(task: TaskInfo): 'danger' | 'warning' | 'info' {
  const value = urgencyOf(task)
  if (value === 'overdue') return 'danger'
  if (value === 'urgent') return 'warning'
  return 'info'
}
function remainingText(deadline: string): string {
  const diff = new Date(deadline).getTime() - Date.now()
  if (diff < 0) return `已逾期 ${Math.max(Math.ceil(-diff / 86400000), 1)} 天`
  const hours = Math.floor(diff / 3600000)
  return hours < 24 ? `剩余 ${Math.max(hours, 1)} 小时` : `剩余 ${Math.floor(hours / 24)} 天`
}

const urgent = computed(() => rows.value.filter((task) => urgencyOf(task) === 'urgent'))
const overdue = computed(() => rows.value.filter((task) => urgencyOf(task) === 'overdue'))
const nearestText = computed(() =>
  rows.value.length ? formatDateTime(rows.value[0].deadline) : '—'
)

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await taskApi.list(1, 100, undefined, undefined, 'PENDING')
    rows.value = [...result.records].sort(
      (a, b) => new Date(a.deadline).getTime() - new Date(b.deadline).getTime()
    )
  } catch (e) {
    error.value = apiErrorMessage(e, '待办任务加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.analysis-page {
  display: flex;
  flex-direction: column;
  gap: var(--aies-gap);
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.page-head h3 {
  margin: 0;
  font-size: 15px;
  color: var(--aies-ink);
}
.page-head p {
  margin: 4px 0 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--aies-ink3);
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--aies-gap);
}
.down {
  color: var(--aies-danger);
  font-weight: 600;
}
.warn {
  color: var(--aies-brand);
  font-weight: 600;
}
</style>
