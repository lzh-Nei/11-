<template>
  <!-- 状态标签：全站状态色统一映射表出口（constants/status.ts），禁裸枚举 -->
  <span class="status-tag" :class="`tone-${meta.tone}`">{{ meta.label }}</span>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { statusMeta } from '@/constants/status'

const props = defineProps<{ status: string | null | undefined }>()
const meta = computed(() => statusMeta(props.status))
</script>

<style scoped>
.status-tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: var(--aies-radius-pill);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}
.tone-ok {
  background: var(--aies-success-soft);
  color: var(--aies-success-text);
}
.tone-warn {
  background: var(--aies-warn-soft);
  color: var(--aies-warn-text);
}
.tone-err {
  background: var(--aies-danger-soft);
  color: var(--aies-danger-strong);
}
.tone-teal {
  background: var(--aies-teal-soft);
  color: var(--aies-teal-text);
}
.tone-muted {
  background: var(--aies-neutral-soft);
  color: var(--aies-neutral-text);
}
</style>
