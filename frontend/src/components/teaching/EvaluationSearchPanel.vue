<template>
  <!-- 评价记录检索：在已复核归档中按学生/任务/班级/分数段检索 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>评价记录检索</h3>
        <p>在已复核归档中按学生、任务、班级与分数段检索历史评价</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <div class="toolbar">
      <el-input
        v-model="keyword"
        class="f-kw"
        placeholder="学生 / 任务 / 文件名"
        clearable
      />
      <el-select v-model="classId" class="f-class" clearable placeholder="全部班级">
        <el-option
          v-for="item in classes"
          :key="item.id"
          :label="item.className"
          :value="item.id"
        />
      </el-select>
      <el-select v-model="band" class="f-band">
        <el-option v-for="item in BANDS" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <span class="dim">共 {{ filteredRows.length }} 条</span>
    </div>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="暂无已复核记录——复核归档后可在此检索"
      action-text="去评价与复核"
      @action="router.push('/modules?group=teaching&child=review')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="已复核记录" :value="rows.length" unit="条" />
        <StatCard label="平均分" :value="avgScore" />
        <StatCard label="覆盖学生" :value="studentCount" unit="人" />
        <StatCard label="覆盖任务" :value="taskCount" unit="个" />
      </div>

      <ChartPanel
        title="检索结果"
        hint="点击查看评价可打开完整指标得分与评语"
        :empty="!filteredRows.length"
        empty-text="没有符合条件的记录"
      >
        <el-table :data="filteredRows" stripe size="small">
          <el-table-column prop="taskTitle" label="任务" min-width="170" />
          <el-table-column prop="className" label="班级" width="130" />
          <el-table-column label="学生" width="110">
            <template #default="{ row }">{{ row.studentName ?? row.studentUsername ?? '—' }}</template>
          </el-table-column>
          <el-table-column prop="fileName" label="提交文件" min-width="180" />
          <el-table-column label="总分" width="80">
            <template #default="{ row }">{{ row.totalScore ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="评价方" width="120">
            <template #default="{ row }">{{ row.lastEvaluator || '—' }}</template>
          </el-table-column>
          <el-table-column label="复核时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.evaluationUpdateTime) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.evaluationId"
                size="small"
                text
                type="primary"
                @click="router.push(`/evaluations/${row.evaluationId}`)"
              >
                查看评价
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
import { adminApi, type AdminClass } from '@/api/admin'
import { teacherWorkflowApi, type TeacherWorkflowRow } from '@/api/teacherWorkflow'
import { useAuthStore } from '@/stores/auth'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const BANDS = [
  { value: 'all', label: '全部分数' },
  { value: '90', label: '90 分以上' },
  { value: '80', label: '80-89 分' },
  { value: '70', label: '70-79 分' },
  { value: '60', label: '60-69 分' },
  { value: '0', label: '60 分以下' }
]

const auth = useAuthStore()
const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TeacherWorkflowRow[]>([])
const classes = ref<AdminClass[]>([])
const keyword = ref('')
const classId = ref<number | undefined>(undefined)
const band = ref('all')

function inBand(score: number | null): boolean {
  if (band.value === 'all') return true
  if (score == null) return false
  if (band.value === '90') return score >= 90
  if (band.value === '80') return score >= 80 && score < 90
  if (band.value === '70') return score >= 70 && score < 80
  if (band.value === '60') return score >= 60 && score < 70
  return score < 60
}

const filteredRows = computed(() => {
  const text = keyword.value.trim().toLowerCase()
  return rows.value.filter((row) => {
    if (classId.value && row.classId !== classId.value) return false
    if (!inBand(row.totalScore == null ? null : Number(row.totalScore))) return false
    if (!text) return true
    return [row.studentName, row.studentUsername, row.taskTitle, row.fileName]
      .filter(Boolean)
      .some((value) => String(value).toLowerCase().includes(text))
  })
})
const scores = computed(() =>
  filteredRows.value.filter((row) => row.totalScore != null).map((row) => Number(row.totalScore))
)
const avgScore = computed(() =>
  scores.value.length
    ? (scores.value.reduce((sum, value) => sum + value, 0) / scores.value.length).toFixed(1)
    : '—'
)
const studentCount = computed(
  () => new Set(filteredRows.value.map((row) => row.studentId)).size
)
const taskCount = computed(() => new Set(filteredRows.value.map((row) => row.taskId)).size)

async function load() {
  loading.value = true
  error.value = null
  try {
    const [history, classPage] = await Promise.all([
      teacherWorkflowApi.list({ page: 1, size: 100, stage: 'history' }),
      adminApi.classes(1, 100)
    ])
    rows.value = history.records
    classes.value = classPage.records.filter((item) => item.teacherId === auth.me?.id)
  } catch (e) {
    error.value = apiErrorMessage(e, '评价记录加载失败，请稍后重试')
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
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.f-kw {
  flex: 1 1 220px;
  min-width: 180px;
  max-width: 260px;
}
.f-class {
  width: 160px;
}
.f-band {
  width: 140px;
}
@media (max-width: 640px) {
  .f-kw,
  .f-class,
  .f-band {
    width: 100%;
    max-width: none;
    flex: 1 1 100%;
  }
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--aies-gap);
}
.dim {
  font-size: 12px;
  color: var(--aies-ink3);
}
</style>
