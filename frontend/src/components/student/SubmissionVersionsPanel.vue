<template>
  <!-- 提交版本记录（学生）：按任务归并历次提交版本，便于管理重交与历史文件 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>提交版本记录</h3>
        <p>按任务归并本人的历次提交版本，查看重交次数、解析与评价状态</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!groups.length"
      description="还没有提交记录——去任务中心提交第一份作业"
      action-text="去任务中心"
      @action="router.push('/tasks')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="涉及任务" :value="groups.length" unit="个" />
        <StatCard label="提交版本" :value="totalVersions" unit="份" />
        <StatCard label="多次提交任务" :value="multiVersionTasks" unit="个" />
        <StatCard label="待出分版本" :value="pendingVersions" unit="份" />
      </div>

      <ChartPanel title="任务版本明细" hint="点击任务展开版本列表，版本号由新到旧">
        <el-collapse>
          <el-collapse-item v-for="group in groups" :key="group.taskId" :name="group.taskId">
            <template #title>
              <div class="group-title">
                <b>{{ group.title }}</b>
                <el-tag size="small" type="info">{{ group.versions.length }} 个版本</el-tag>
                <el-tag v-if="group.versions.length > 1" size="small" type="warning">有重交</el-tag>
                <span v-if="group.latestScore != null" class="latest">
                  最新得分 <b>{{ group.latestScore }}</b>
                </span>
              </div>
            </template>
            <el-table :data="group.versions" stripe size="small">
              <el-table-column label="版本" width="70">
                <template #default="{ row }">v{{ row.versionNo }}</template>
              </el-table-column>
              <el-table-column prop="fileName" label="文件" min-width="220" />
              <el-table-column label="文件处理" width="105">
                <template #default="{ row }"><StatusTag :status="row.parseStatus" /></template>
              </el-table-column>
              <el-table-column label="评价状态" width="105">
                <template #default="{ row }"><StatusTag :status="row.evaluationStatus" /></template>
              </el-table-column>
              <el-table-column label="得分" width="80">
                <template #default="{ row }">
                  <b v-if="row.totalScore != null">{{ row.totalScore }}</b>
                  <span v-else class="dim">—</span>
                </template>
              </el-table-column>
              <el-table-column label="提交时间" width="170">
                <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
              </el-table-column>
            </el-table>
          </el-collapse-item>
        </el-collapse>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { submissionApi, type SubmissionMine } from '@/api/submission'
import { taskApi } from '@/api/task'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'
import StatusTag from '@/components/ui/StatusTag.vue'

interface VersionGroup {
  taskId: number
  title: string
  versions: SubmissionMine[]
  latestScore: number | null
}

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<SubmissionMine[]>([])
const taskNames = ref<Record<number, string>>({})

const groups = computed<VersionGroup[]>(() => {
  const grouped = new Map<number, SubmissionMine[]>()
  rows.value.forEach((row) => {
    const list = grouped.get(row.taskId) ?? []
    list.push(row)
    grouped.set(row.taskId, list)
  })
  return [...grouped.entries()]
    .map(([taskId, versions]) => {
      const sorted = [...versions].sort((a, b) => b.versionNo - a.versionNo)
      return {
        taskId,
        title: taskNames.value[taskId] ?? `任务 #${taskId}`,
        versions: sorted,
        latestScore: sorted.find((item) => item.totalScore != null)?.totalScore ?? null
      }
    })
    .sort((a, b) => {
      const left = new Date(a.versions[0].createTime).getTime()
      const right = new Date(b.versions[0].createTime).getTime()
      return right - left
    })
})
const totalVersions = computed(() => rows.value.length)
const multiVersionTasks = computed(
  () => groups.value.filter((group) => group.versions.length > 1).length
)
const pendingVersions = computed(
  () => rows.value.filter((row) => row.evaluationStatus === 'PENDING').length
)

async function load() {
  loading.value = true
  error.value = null
  try {
    const [submissions, tasks] = await Promise.all([
      submissionApi.mine(1, 100),
      taskApi.list(1, 100)
    ])
    taskNames.value = Object.fromEntries(tasks.records.map((task) => [task.id, task.title]))
    rows.value = submissions.records
  } catch (e) {
    error.value = apiErrorMessage(e, '提交版本加载失败，请稍后重试')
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
.group-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.group-title b {
  font-size: 13.5px;
  color: var(--aies-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.latest {
  margin-left: auto;
  font-size: 12px;
  color: var(--aies-ink3);
}
.latest b {
  color: var(--aies-brand);
}
.dim {
  color: var(--aies-ink3);
}
</style>
