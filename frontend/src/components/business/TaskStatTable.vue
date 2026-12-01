<template>
  <el-table :data="rows" stripe size="small">
    <el-table-column prop="title" label="任务" min-width="180" />
    <el-table-column label="提交" width="80">
      <template #default="{ row }">{{ row.submitted }}</template>
    </el-table-column>
    <el-table-column label="已出分" width="90">
      <template #default="{ row }">{{ row.scored }}</template>
    </el-table-column>
    <el-table-column label="平均分" width="90">
      <template #default="{ row }">
        {{ row.avgScore == null ? '—' : Number(row.avgScore).toFixed(1) }}
      </template>
    </el-table-column>
    <el-table-column label="出分率" width="100">
      <template #default="{ row }">{{ scoreRate(row) }}</template>
    </el-table-column>
  </el-table>
</template>

<script setup lang="ts">
import type { TaskStat } from '@/api/report'
import { scoreRate } from '@/utils/reportStats'

defineProps<{ rows: TaskStat[] }>()
</script>
