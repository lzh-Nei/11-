<template>
  <!-- 任务状态筛选条：chips 单选（全站状态字典出中文名） -->
  <div class="task-filter-bar">
    <button
      v-for="opt in options"
      :key="opt.value"
      class="filter-chip"
      :class="{ on: modelValue === opt.value }"
      type="button"
      :aria-pressed="modelValue === opt.value"
      @click="select(opt.value)"
    >
      {{ opt.label }}
    </button>
  </div>
</template>

<script setup lang="ts">
import { statusMeta } from '@/constants/status'

const props = withDefaults(
  defineProps<{
    modelValue: string
    options?: { value: string; label: string }[]
    /** 允许再次点击已选 chip 取消筛选（无「全部」选项时使用） */
    allowDeselect?: boolean
  }>(),
  {
    allowDeselect: false,
    options: () => [
      { value: '', label: '全部' },
      { value: 'PUBLISHED', label: statusMeta('PUBLISHED').label },
      { value: 'DRAFT', label: statusMeta('DRAFT').label },
      { value: 'CLOSED', label: statusMeta('CLOSED').label }
    ]
  }
)
const emit = defineEmits<{ 'update:modelValue': [v: string] }>()

function select(value: string) {
  emit('update:modelValue', props.allowDeselect && props.modelValue === value ? '' : value)
}
</script>

<style scoped>
.task-filter-bar {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.filter-chip {
  padding: 5px 14px;
  border-radius: var(--aies-radius-pill);
  border: 1px solid var(--aies-border);
  background: var(--aies-surface);
  color: var(--aies-ink2);
  font-size: 13px;
  cursor: pointer;
  transition: all var(--aies-t);
}
.filter-chip:hover {
  border-color: var(--aies-ink4);
  color: var(--aies-ink);
}
.filter-chip:focus-visible {
  outline: 2px solid var(--aies-brand);
  outline-offset: 2px;
}
.filter-chip:active {
  transform: translateY(1px);
}
.filter-chip.on {
  background: var(--aies-brand);
  border-color: var(--aies-brand);
  color: #fff;
  font-weight: 600;
}
@media (max-width: 640px) {
  .filter-chip {
    min-height: 32px;
    padding-top: 7px;
    padding-bottom: 7px;
  }
}
</style>
