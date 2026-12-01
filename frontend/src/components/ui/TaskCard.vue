<template>
  <!-- 任务卡：标题+状态标签+指标权重 chips+截止徽标+主操作（clickable 时整卡可点进详情） -->
  <div
    class="task-card"
    :class="{ clickable }"
    :role="isInteractive ? 'button' : undefined"
    :tabindex="isInteractive ? 0 : undefined"
    :aria-label="isInteractive ? `查看任务：${task.title}` : undefined"
    @click="clickable && emit('open')"
    @keydown.enter.prevent="activate"
    @keydown.space.prevent="activate"
  >
    <div class="tc-head">
      <b class="tc-title">{{ task.title }}</b>
      <span class="tc-tags">
        <span v-if="submitLabel" class="tc-submit" :class="{ done: task.mySubmissionStatus === 'EVALUATED' }">
          {{ submitLabel }}
        </span>
        <StatusTag :status="task.status" />
      </span>
    </div>
    <p v-if="task.description" class="tc-desc">{{ task.description }}</p>
    <p class="tc-meta">
      <span>班级：{{ task.className || '—' }}</span>
      <span>教师：{{ task.teacherName || '—' }}</span>
    </p>
    <div class="tc-metrics">
      <span v-for="m in task.metrics" :key="m.id" class="metric-chip">
        {{ m.metricName }} <b>{{ m.weight }}%</b>
      </span>
    </div>
    <div class="tc-foot">
      <span class="tc-publish">{{
        task.publishTime ? `发布于 ${formatDateTime(task.publishTime)}` : '尚未发布'
      }}</span>
      <DeadlineBadge :deadline="task.deadline" :status="task.status" />
    </div>
    <div v-if="$slots.default" class="tc-action" @click.stop>
      <slot />
    </div>
  </div>
</template>

<script setup lang="ts">
import type { TaskInfo } from '@/api/task'
import { computed, useSlots } from 'vue'
import { formatDateTime } from '@/utils/format'
import { taskSubmitLabel } from '@/utils/taskState'
import StatusTag from './StatusTag.vue'
import DeadlineBadge from './DeadlineBadge.vue'

const props = withDefaults(defineProps<{ task: TaskInfo; clickable?: boolean }>(), {
  clickable: true
})
const emit = defineEmits<{ open: [] }>()
const slots = useSlots()

const submitLabel = computed(() => taskSubmitLabel(props.task))
/** 含操作按钮时不再声明 role=button：避免交互控件嵌套在 button 语义内（ARIA 无效） */
const isInteractive = computed(() => props.clickable && !slots.default)

/** 键盘可达：Enter/Space 与点击同义 */
function activate(): void {
  if (isInteractive.value) emit('open')
}
</script>

<style scoped>
.task-card {
  background: var(--aies-surface);
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  box-shadow: var(--aies-shadow);
  padding: var(--aies-gap-lg);
  transition:
    box-shadow var(--aies-t),
    transform var(--aies-t);
}
.task-card.clickable {
  cursor: pointer;
}
.task-card.clickable:hover {
  box-shadow: var(--aies-shadow-hover);
  transform: var(--aies-lift);
}
.task-card.clickable:focus-visible {
  outline: 2px solid var(--aies-brand);
  outline-offset: 2px;
}
.tc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.tc-title {
  min-width: 0;
  flex: 1;
  font-size: 15px;
  color: var(--aies-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tc-tags {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex: none;
}
.tc-submit {
  font-size: 11.5px;
  padding: 1px 8px;
  border-radius: var(--aies-radius-pill);
  background: var(--aies-warn-soft);
  color: var(--aies-warn-text);
  white-space: nowrap;
}
.tc-submit.done {
  background: var(--aies-success-soft);
  color: var(--aies-success-text);
}
.tc-desc {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--aies-ink2);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.tc-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}
.tc-meta {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  margin: 8px 0 0;
  font-size: 12.5px;
  color: var(--aies-ink3);
}
.metric-chip {
  font-size: 12px;
  padding: 3px 10px;
  border-radius: var(--aies-radius-pill);
  background: var(--aies-paper);
  border: 1px solid var(--aies-border);
  color: var(--aies-ink2);
}
.metric-chip b {
  color: var(--aies-brand);
  font-family: var(--aies-mono, monospace);
}
.tc-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 12px;
}
.tc-publish {
  font-size: 12px;
  color: var(--aies-ink3);
}
.tc-action {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px dashed var(--aies-border);
  display: flex;
  gap: 10px;
  justify-content: flex-end;
}
</style>
