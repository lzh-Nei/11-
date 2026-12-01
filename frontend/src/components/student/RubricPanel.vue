<template>
  <!-- 评分标准速查（学生）：按任务查看评分指标与权重，提交前对照写作 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>评分标准速查</h3>
        <p>选择任务查看评分指标、权重与时间要求；权重合计固定为 100%</p>
      </div>
      <div class="actions">
        <el-select
          v-if="tasks.length"
          v-model="selectedId"
          size="small"
          placeholder="选择任务"
          style="width: 240px"
        >
          <el-option v-for="task in tasks" :key="task.id" :label="task.title" :value="task.id" />
        </el-select>
        <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
      </div>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!tasks.length"
      description="暂无已发布任务——教师发布任务后可在此查看评分标准"
      action-text="去任务中心"
      @action="router.push('/tasks')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="评分指标" :value="metrics.length" unit="项" />
        <StatCard label="权重合计" :value="`${weightSum}%`" :footnote="weightSum === 100 ? '符合要求' : '指标配置异常，请联系教师'" />
        <StatCard label="截止时间" :value="formatDateTime(selectedTask?.deadline)" />
        <StatCard label="所属班级" :value="selectedTask?.className ?? '—'" />
      </div>

      <ChartPanel title="指标与权重" hint="权重越高，该维度对总分影响越大">
        <el-table :data="metrics" stripe size="small">
          <el-table-column label="序号" width="70">
            <template #default="{ $index }">{{ $index + 1 }}</template>
          </el-table-column>
          <el-table-column prop="metricName" label="评分指标" min-width="200" />
          <el-table-column label="权重" width="90">
            <template #default="{ row }"><b>{{ row.weight }}%</b></template>
          </el-table-column>
          <el-table-column label="权重占比" min-width="220">
            <template #default="{ row }">
              <div class="bar-track">
                <i :style="{ width: `${Math.max(Number(row.weight), 2)}%` }"></i>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="折算满分" width="100">
            <template #default="{ row }">{{ Number(row.weight).toFixed(0) }} 分</template>
          </el-table-column>
        </el-table>
      </ChartPanel>

      <ChartPanel v-if="selectedTask?.description" title="任务说明" hint="提交前请确认覆盖要求">
        <p class="desc">{{ selectedTask.description }}</p>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { taskApi, type TaskInfo } from '@/api/task'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const tasks = ref<TaskInfo[]>([])
const selectedId = ref<number | null>(null)

const selectedTask = computed(
  () => tasks.value.find((task) => task.id === selectedId.value) ?? tasks.value[0] ?? null
)
const metrics = computed(() =>
  [...(selectedTask.value?.metrics ?? [])].sort((a, b) => a.sortOrder - b.sortOrder)
)
const weightSum = computed(() =>
  Number(metrics.value.reduce((sum, item) => sum + Number(item.weight || 0), 0).toFixed(1))
)

watch(
  tasks,
  (list) => {
    if (list.length && !list.some((task) => task.id === selectedId.value)) {
      selectedId.value = list[0].id
    }
  },
  { immediate: true }
)

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await taskApi.list(1, 100)
    tasks.value = result.records
  } catch (e) {
    error.value = apiErrorMessage(e, '评分标准加载失败，请稍后重试')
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
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--aies-gap);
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
.desc {
  margin: 0;
  font-size: 13px;
  line-height: 1.9;
  color: var(--aies-ink2);
  white-space: pre-wrap;
}
</style>
