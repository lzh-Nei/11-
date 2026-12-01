<template>
  <!-- 复核工作量（教师）：待 AI 评价、待复核、已复核归档的队列规模与最近待复核清单 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>复核工作量</h3>
        <p>统计你所负责任务的评价队列规模，按待办优先级安排复核节奏</p>
      </div>
      <div class="actions">
        <el-button size="small" @click="goWorkflow">打开评价与复核</el-button>
        <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
      </div>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="全部提交" :value="counts.all" unit="份" />
        <StatCard label="待 AI 评价" :value="counts.ai" unit="份" footnote="尚未出分或 AI 失败" />
        <StatCard label="待复核" :value="counts.review" unit="份" footnote="AI 已出分待教师确认" />
        <StatCard label="已复核归档" :value="counts.history" unit="份" />
      </div>

      <ChartPanel title="队列规模对比" hint="按当前待办状态统计">
        <div class="bar-list">
          <div v-for="item in queueBars" :key="item.label" class="bar-row">
            <span class="bar-label">{{ item.label }}</span>
            <div class="bar-track">
              <i :style="{ width: barWidth(item.count, maxCount) }"></i>
            </div>
            <b class="bar-count">{{ item.count }}</b>
          </div>
        </div>
      </ChartPanel>

      <ChartPanel
        title="最近待复核"
        hint="按提交时间倒序，最多展示 5 条"
        :empty="!pending.length"
        empty-text="当前没有待复核的提交"
      >
        <el-table :data="pending" stripe size="small">
          <el-table-column prop="taskTitle" label="任务" min-width="170" />
          <el-table-column prop="studentName" label="学生" width="110" />
          <el-table-column prop="className" label="班级" width="140" />
          <el-table-column label="提交时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.submitTime) }}</template>
          </el-table-column>
          <el-table-column label="总分" width="80">
            <template #default="{ row }">
              <b v-if="row.totalScore != null">{{ row.totalScore }}</b>
              <span v-else class="dim">—</span>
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
import { teacherWorkflowApi, type TeacherWorkflowRow } from '@/api/teacherWorkflow'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import { barWidth } from '@/utils/reportStats'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const counts = ref({ all: 0, ai: 0, review: 0, history: 0 })
const pending = ref<TeacherWorkflowRow[]>([])

const queueBars = computed(() => [
  { label: '待 AI 评价', count: counts.value.ai },
  { label: '待复核', count: counts.value.review },
  { label: '已复核', count: counts.value.history }
])
const maxCount = computed(() => Math.max(1, ...queueBars.value.map((item) => item.count)))

function goWorkflow() {
  router.push('/modules?group=teaching&child=review')
}

async function load() {
  loading.value = true
  error.value = null
  try {
    const [all, ai, review, history, recent] = await Promise.all([
      teacherWorkflowApi.list({ page: 1, size: 1, stage: 'all' }),
      teacherWorkflowApi.list({ page: 1, size: 1, stage: 'ai' }),
      teacherWorkflowApi.list({ page: 1, size: 1, stage: 'review' }),
      teacherWorkflowApi.list({ page: 1, size: 1, stage: 'history' }),
      teacherWorkflowApi.list({ page: 1, size: 5, stage: 'review' })
    ])
    counts.value = {
      all: all.total,
      ai: ai.total,
      review: review.total,
      history: history.total
    }
    pending.value = recent.records
  } catch (e) {
    error.value = apiErrorMessage(e, '复核队列加载失败，请稍后重试')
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
.actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: var(--aies-gap);
}
.bar-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 4px 0;
}
.bar-row {
  display: grid;
  grid-template-columns: 110px 1fr 40px;
  align-items: center;
  gap: 10px;
}
.bar-label {
  font-size: 12.5px;
  color: var(--aies-ink3);
}
.bar-track {
  height: 10px;
  border-radius: 999px;
  background: var(--aies-paper);
  overflow: hidden;
}
.bar-track i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--aies-brand);
  transition: width var(--aies-t);
}
.bar-count {
  font: 600 12px var(--aies-mono, monospace);
  color: var(--aies-ink2);
  text-align: right;
}
.dim {
  color: var(--aies-ink3);
}
</style>
