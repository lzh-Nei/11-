<template>
  <!-- 学生成绩排名（教师）：按已复核归档成绩聚合学生平均分与最高分 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>学生成绩排名</h3>
        <p>基于已复核归档的评价结果，按学生统计平均分与最高分，识别需要重点辅导的学生</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!ranking.length"
      description="暂无已复核成绩——完成复核归档后自动生成排名"
      action-text="去评价与复核"
      @action="router.push('/modules?group=teaching&child=review')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="参与学生" :value="ranking.length" unit="人" />
        <StatCard label="已复核份数" :value="totalScored" unit="份" />
        <StatCard label="学生平均分" :value="classAvg" :footnote="`基于 ${ranking.length} 名学生`" />
        <StatCard label="最高平均分" :value="ranking[0].avgScore.toFixed(1)" :footnote="ranking[0].name" />
      </div>

      <ChartPanel title="学生平均分排名" hint="已复核成绩；同一学生多次任务取平均">
        <el-table :data="visibleRows" stripe size="small">
          <el-table-column label="排名" width="70">
            <template #default="{ $index }">
              <b class="rank" :class="{ top: $index < 3 }">{{ $index + 1 }}</b>
            </template>
          </el-table-column>
          <el-table-column prop="name" label="学生" width="120" />
          <el-table-column label="班级" min-width="150">
            <template #default="{ row }">{{ row.className ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="已复核" width="100">
            <template #default="{ row }">{{ row.count }} 份</template>
          </el-table-column>
          <el-table-column label="平均分" width="110">
            <template #default="{ row }">
              <b>{{ row.avgScore.toFixed(1) }}</b>
            </template>
          </el-table-column>
          <el-table-column label="最高分" width="100">
            <template #default="{ row }">{{ row.maxScore }}</template>
          </el-table-column>
          <el-table-column label="水平" width="110">
            <template #default="{ row }">
              <el-tag :type="row.avgScore >= classAvgValue ? 'success' : 'warning'" size="small">
                {{ row.avgScore >= classAvgValue ? '高于均分' : '低于均分' }}
              </el-tag>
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
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

interface RankRow {
  studentId: number
  name: string
  className: string | null
  count: number
  avgScore: number
  maxScore: number
}

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TeacherWorkflowRow[]>([])

const ranking = computed<RankRow[]>(() => {
  const grouped = new Map<number, { name: string; className: string | null; scores: number[] }>()
  rows.value.forEach((row) => {
    if (row.totalScore == null) return
    const item = grouped.get(row.studentId) ?? {
      name: row.studentName || row.studentUsername || `学生${row.studentId}`,
      className: row.className,
      scores: []
    }
    item.scores.push(Number(row.totalScore))
    grouped.set(row.studentId, item)
  })
  return [...grouped.entries()]
    .map(([studentId, item]) => ({
      studentId,
      name: item.name,
      className: item.className,
      count: item.scores.length,
      avgScore: item.scores.reduce((sum, value) => sum + value, 0) / item.scores.length,
      maxScore: Math.max(...item.scores)
    }))
    .sort((a, b) => b.avgScore - a.avgScore)
})
const visibleRows = computed(() => ranking.value.slice(0, 20))
const totalScored = computed(() => ranking.value.reduce((sum, row) => sum + row.count, 0))
const classAvgValue = computed(() => {
  if (!ranking.value.length) return 0
  const sum = ranking.value.reduce((acc, row) => acc + row.avgScore, 0)
  return sum / ranking.value.length
})
const classAvg = computed(() => classAvgValue.value.toFixed(1))

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await teacherWorkflowApi.list({ page: 1, size: 100, stage: 'history' })
    rows.value = result.records
  } catch (e) {
    error.value = apiErrorMessage(e, '学生成绩加载失败，请稍后重试')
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
.rank {
  display: inline-block;
  min-width: 22px;
  text-align: center;
  font: 600 13px var(--aies-mono, monospace);
  color: var(--aies-ink2);
}
.rank.top {
  color: var(--aies-brand);
}
</style>
