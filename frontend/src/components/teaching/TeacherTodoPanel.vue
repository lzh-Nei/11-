<template>
  <!-- 教学待办工作台：聚合草稿、待 AI、待复核与被指派申诉四类待办 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>教学待办工作台</h3>
        <p>汇总需要你处理的四类教务待办，按优先级直接进入对应模块</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <template v-else>
      <div class="todo-grid">
        <article v-for="item in todos" :key="item.key" class="todo-card">
          <div class="todo-head">
            <span class="todo-label">{{ item.label }}</span>
            <el-tag :type="item.count > 0 ? 'warning' : 'info'" size="small">
              {{ item.count > 0 ? '待处理' : '已清空' }}
            </el-tag>
          </div>
          <p class="todo-count">{{ item.count }}<small>{{ item.unit }}</small></p>
          <p class="todo-hint">{{ item.hint }}</p>
          <el-button size="small" type="primary" plain @click="router.push(item.to)">
            {{ item.action }}
          </el-button>
        </article>
      </div>

      <ChartPanel
        title="最近待复核"
        hint="按提交时间倒序，最多 5 条"
        :empty="!pendingReview.length"
        empty-text="当前没有待复核提交"
      >
        <el-table :data="pendingReview" stripe size="small">
          <el-table-column prop="taskTitle" label="任务" min-width="170" />
          <el-table-column prop="studentName" label="学生" width="110" />
          <el-table-column prop="className" label="班级" width="140" />
          <el-table-column label="提交时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.submitTime) }}</template>
          </el-table-column>
          <el-table-column label="总分" width="80">
            <template #default="{ row }">{{ row.totalScore ?? '—' }}</template>
          </el-table-column>
        </el-table>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { taskApi } from '@/api/task'
import { teacherWorkflowApi, type TeacherWorkflowRow } from '@/api/teacherWorkflow'
import { evaluationApi } from '@/api/evaluation'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const counts = ref({ draft: 0, ai: 0, review: 0, appeal: 0 })
const pendingReview = ref<TeacherWorkflowRow[]>([])

const todos = computed(() => [
  {
    key: 'draft',
    label: '草稿待发布',
    count: counts.value.draft,
    unit: '个任务',
    hint: '保存为草稿但还未发布给学生的任务',
    action: '去草稿箱',
    to: '/modules?group=teaching&child=task-drafts'
  },
  {
    key: 'ai',
    label: '待 AI 评价',
    count: counts.value.ai,
    unit: '份提交',
    hint: '尚未发起 AI 评价或 AI 处理中/失败',
    action: '去提交队列',
    to: '/modules?group=teaching&child=review'
  },
  {
    key: 'review',
    label: '待复核',
    count: counts.value.review,
    unit: '份评价',
    hint: 'AI 已出分，等待教师确认或改分',
    action: '去复核',
    to: '/modules?group=teaching&child=review'
  },
  {
    key: 'appeal',
    label: '被指派申诉',
    count: counts.value.appeal,
    unit: '条申诉',
    hint: '学生申诉后随机改派给你的复核申请',
    action: '去处理申诉',
    to: '/modules?group=teaching&child=appeal-assigned'
  }
])

async function load() {
  loading.value = true
  error.value = null
  try {
    const [drafts, ai, review, appeals, recent] = await Promise.all([
      taskApi.list(1, 1, 'DRAFT'),
      teacherWorkflowApi.list({ page: 1, size: 1, stage: 'ai' }),
      teacherWorkflowApi.list({ page: 1, size: 1, stage: 'review' }),
      evaluationApi.assignedAppeals(1, 1),
      teacherWorkflowApi.list({ page: 1, size: 5, stage: 'review' })
    ])
    counts.value = {
      draft: drafts.total,
      ai: ai.total,
      review: review.total,
      appeal: appeals.total
    }
    pendingReview.value = recent.records
  } catch (e) {
    error.value = apiErrorMessage(e, '待办数据加载失败，请稍后重试')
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
.todo-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
  gap: var(--aies-gap);
}
.todo-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: var(--aies-gap);
  background: var(--aies-surface);
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  box-shadow: var(--aies-shadow);
}
.todo-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.todo-label {
  font-size: 13px;
  color: var(--aies-ink2);
}
.todo-count {
  margin: 0;
  font: 700 26px var(--aies-mono, monospace);
  color: var(--aies-ink);
}
.todo-count small {
  margin-left: 4px;
  font-size: 12px;
  font-weight: 400;
  color: var(--aies-ink3);
}
.todo-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--aies-ink3);
}
.todo-card .el-button {
  align-self: flex-start;
}
</style>
