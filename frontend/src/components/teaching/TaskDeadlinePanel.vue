<template>
  <!-- 截止任务看板：按剩余时间排列本人任务，识别即将截止与已截止任务 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>截止任务看板</h3>
        <p>按剩余时间排列已发布任务，48 小时内截止与已截止任务单独提示</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="还没有已发布任务——在任务列表发布任务后可在此跟踪截止情况"
      action-text="去任务列表"
      @action="router.push('/modules?group=teaching&child=task-list')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="进行中" :value="counts.running" unit="个" />
        <StatCard label="48 小时内截止" :value="counts.soon" unit="个" />
        <StatCard label="已截止" :value="counts.ended" unit="个" />
        <StatCard label="累计提交" :value="totalSubmissions" unit="份" />
      </div>

      <ChartPanel title="任务截止清单" hint="按截止时间由近到远">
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
              <span :class="statusOf(row) === 'ended' ? 'down' : statusOf(row) === 'soon' ? 'warn' : ''">
                {{ remainingText(row.deadline) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="提交数" width="90">
            <template #default="{ row }">{{ row.submissionCount }}</template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="tagType(row)" size="small">{{ statusLabel(row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="140">
            <template #default>
              <el-button
                size="small"
                text
                type="primary"
                @click="router.push('/modules?group=teaching&child=review')"
              >
                查看提交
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
import { DEADLINE_SOON_HOURS } from '@/constants/teaching'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const SOON_MS = DEADLINE_SOON_HOURS * 3600 * 1000

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TaskInfo[]>([])

function statusOf(task: TaskInfo): 'ended' | 'soon' | 'running' {
  const diff = new Date(task.deadline).getTime() - Date.now()
  if (diff < 0) return 'ended'
  if (diff <= SOON_MS) return 'soon'
  return 'running'
}
function statusLabel(task: TaskInfo): string {
  const value = statusOf(task)
  if (value === 'ended') return '已截止'
  if (value === 'soon') return '即将截止'
  return '进行中'
}
function tagType(task: TaskInfo): 'danger' | 'warning' | 'success' {
  const value = statusOf(task)
  if (value === 'ended') return 'danger'
  if (value === 'soon') return 'warning'
  return 'success'
}
function remainingText(deadline: string): string {
  const diff = new Date(deadline).getTime() - Date.now()
  if (diff < 0) return `已截止 ${Math.max(Math.ceil(-diff / 86400000), 1)} 天`
  const hours = Math.floor(diff / 3600000)
  return hours < 24 ? `剩余 ${Math.max(hours, 1)} 小时` : `剩余 ${Math.floor(hours / 24)} 天`
}

const counts = computed(() => {
  const result = { running: 0, soon: 0, ended: 0 }
  rows.value.forEach((task) => {
    result[statusOf(task)] += 1
  })
  return result
})
const totalSubmissions = computed(() =>
  rows.value.reduce((sum, task) => sum + Number(task.submissionCount ?? 0), 0)
)

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await taskApi.list(1, 100)
    rows.value = result.records
      .filter((task) => task.status !== 'DRAFT')
      .sort((a, b) => new Date(a.deadline).getTime() - new Date(b.deadline).getTime())
  } catch (e) {
    error.value = apiErrorMessage(e, '截止看板加载失败，请稍后重试')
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
