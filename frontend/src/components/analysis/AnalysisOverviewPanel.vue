<template>
  <!-- 学习成绩看板 / 教学成果看板：核心 KPI + 任务表现明细（数据源 /reports/overview[/me]） -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>{{ isTeacher ? '教学成果看板' : '学习成绩看板' }}</h3>
        <p>{{ subtitle }}</p>
      </div>
      <div class="actions">
        <el-dropdown v-if="canExport" trigger="click" :disabled="exporting" @command="exportReport">
          <el-button size="small" plain :loading="exporting">导出报表 ▾</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">Excel 工作簿</el-dropdown-item>
              <el-dropdown-item command="pdf">PDF 文档</el-dropdown-item>
              <el-dropdown-item command="csv">CSV 表格</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
      </div>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!tasks.length"
      description="暂无任务数据——教师发布任务并产生提交后，这里会自动生成统计"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard
          v-for="item in kpis"
          :key="item.label"
          :label="item.label"
          :value="item.value"
          :footnote="item.footnote"
        />
      </div>
      <ChartPanel title="任务表现" hint="提交、出分、平均分与出分率">
        <TaskStatTable :rows="tasks" />
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useReportOverview } from '@/composables/useReportOverview'
import { reportApi } from '@/api/report'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/utils/toast'
import { saveBlob } from '@/utils/file'
import { buildKpis } from '@/utils/reportStats'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'
import TaskStatTable from '@/components/business/TaskStatTable.vue'

const props = defineProps<{ role: 'STUDENT' | 'TEACHER' }>()

const auth = useAuthStore()
const isTeacher = computed(() => props.role === 'TEACHER')
const { overview, loading, error, load } = useReportOverview(props.role)

const tasks = computed(() => overview.value?.tasks ?? [])
const subtitle = computed(() =>
  isTeacher.value
    ? '汇总你所负责任务的提交、出分与平均分，快速定位需要催交或补评的任务'
    : '汇总你本人各任务的提交、出分与平均分，掌握整体学习产出'
)
const kpis = computed(() => {
  const base = buildKpis(tasks.value, isTeacher.value).map((item) => ({ ...item, footnote: '' }))
  const scored = tasks.value.filter((task) => (Number(task.scored) || 0) > 0)
  const avg = scored.length
    ? (
        scored.reduce((sum, task) => sum + (Number(task.avgScore) || 0), 0) / scored.length
      ).toFixed(1)
    : '—'
  return [...base, { label: '任务平均分', value: avg, footnote: '仅统计已出分任务' }]
})

const canExport = computed(
  () => (auth.me?.permissions ?? []).includes('report:export')
)
const exporting = ref(false)

async function exportReport(format: 'csv' | 'xlsx' | 'pdf') {
  if (exporting.value) return
  exporting.value = true
  try {
    const name = isTeacher.value ? '教学分析报表' : '学习分析报表'
    saveBlob(await reportApi.exportFile(format), `${name}-${new Date().toISOString().slice(0, 10)}.${format}`)
  } catch (e) {
    toast.error(e instanceof Error ? e.message : '导出失败', '请稍后重试')
  } finally {
    exporting.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.actions {
  display: flex;
  gap: 8px;
  flex: none;
}
</style>
