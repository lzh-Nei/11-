<template>
  <!-- 评价与复核历史（管理员）：查看教师评价结果与版本链（只读） -->
  <section class="panel">
    <div class="head">
      <h3>评价与复核历史</h3>
      <div class="tools">
        <el-select v-model="status" class="status-select" placeholder="全部状态" @change="reload">
          <el-option label="全部状态" value="" />
          <el-option label="待评价" value="PENDING" />
          <el-option label="已出分" value="AI_DONE" />
          <el-option label="已复核" value="REVIEWED" />
          <el-option label="评价失败" value="FAILED" />
        </el-select>
        <el-button size="small" :loading="loading" @click="reload">刷新</el-button>
      </div>
    </div>
    <p class="hint">查看教师对各项评价的确认、改分与历史版本；管理员为只读视角。</p>

    <DataTableShell
      :loading="loading"
      :error="error"
      :rows="rows"
      :total="total"
      :page="page"
      :page-size="size"
      empty-text="暂无评价记录"
      @retry="load()"
      @page-change="(p: number) => ((page = p), load())"
    >
      <el-table :data="rows" stripe @row-click="openDetail" @sort-change="onSortChange">
        <el-table-column label="任务" min-width="180">
          <template #default="{ row }">{{ row.taskTitle ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="学生" width="120">
          <template #default="{ row }">{{ row.studentName ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="教师" width="120">
          <template #default="{ row }">{{ row.teacherName ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="110" sortable="custom">
          <template #default="{ row }"><StatusTag :status="row.status" /></template>
        </el-table-column>
        <el-table-column prop="totalScore" label="总分" width="90" sortable="custom">
          <template #default="{ row }">
            <span class="mono">{{ row.totalScore ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="版本" width="80">
          <template #default="{ row }">
            <span class="mono">v{{ row.currentVersionNo ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="updateTime" label="更新时间" width="160" sortable="custom">
          <template #default="{ row }">{{ formatDateTime(row.updateTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click.stop="openDetail(row)">
              查看复核历史
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </DataTableShell>

    <section v-if="selected" class="workbench">
      <div class="workbench-head">
        <h3>
          {{ selected.taskTitle || '评价详情' }}
          <span v-if="selected.studentName" class="sub">· {{ selected.studentName }}</span>
          <span class="sub">· 评分与复核历史</span>
        </h3>
        <el-button link type="primary" size="small" @click="selected = null">收起</el-button>
      </div>
      <Evaluate :key="selected.id" :evaluation-id="selected.id" embedded readonly />
    </section>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminApi, type AdminEvaluation } from '@/api/admin'
import { ADMIN_PAGE_SIZE } from '@/constants/admin'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import DataTableShell from '@/components/ui/DataTableShell.vue'
import StatusTag from '@/components/ui/StatusTag.vue'
import Evaluate from '@/views/Evaluate.vue'

const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<AdminEvaluation[]>([])
const total = ref(0)
const page = ref(1)
const size = ADMIN_PAGE_SIZE
const status = ref('')
const sortBy = ref('')
const sortOrder = ref<'asc' | 'desc' | ''>('')
const selected = ref<AdminEvaluation | null>(null)
/** 请求序号：丢弃过期响应，避免慢请求覆盖新结果 */
let requestSeq = 0

/** 表头排序：服务端白名单排序，保证跨页顺序正确 */
function onSortChange({ prop, order }: { prop: string; order: 'ascending' | 'descending' | null }) {
  sortBy.value = order ? prop : ''
  sortOrder.value = order === 'ascending' ? 'asc' : order === 'descending' ? 'desc' : ''
  selected.value = null
  page.value = 1
  load()
}

async function load() {
  const seq = ++requestSeq
  loading.value = true
  error.value = null
  try {
    const result = await adminApi.evaluations({
      page: page.value,
      size,
      status: status.value || undefined,
      sortBy: sortBy.value || undefined,
      sortOrder: sortOrder.value || undefined
    })
    if (seq !== requestSeq) return
    rows.value = result.records
    total.value = result.total
  } catch (e) {
    if (seq !== requestSeq) return
    error.value = apiErrorMessage(e, '评价列表加载失败，请稍后重试')
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function reload() {
  page.value = 1
  // 筛选条件变化后，原详情可能与列表不一致，先收起
  selected.value = null
  load()
}

function openDetail(row: AdminEvaluation) {
  selected.value = row
}

onMounted(load)
</script>

<style scoped>
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}
.head h3 {
  margin: 0;
  font-size: 15px;
  color: var(--aies-ink);
}
.tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.status-select {
  width: 140px;
}
@media (max-width: 640px) {
  .tools {
    width: 100%;
  }
  .status-select {
    width: 100%;
  }
}
.hint {
  margin: 0 0 var(--aies-gap);
  font-size: 12px;
  color: var(--aies-ink3);
  line-height: 1.7;
}
.workbench {
  margin-top: var(--aies-gap);
  padding: var(--aies-gap);
  background: var(--aies-surface);
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  box-shadow: var(--aies-shadow);
}
.workbench-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.workbench-head h3 {
  margin: 0;
  font-size: 14px;
  color: var(--aies-ink);
}
.sub {
  font-weight: 400;
  color: var(--aies-ink3);
}
.mono {
  font-family: var(--aies-mono, monospace);
  font-size: 12.5px;
}
</style>
