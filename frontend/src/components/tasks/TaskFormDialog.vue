<template>
  <el-dialog
    :model-value="modelValue"
    :title="title"
    width="860px"
    destroy-on-close
    :before-close="beforeClose"
    @update:model-value="onVisibleChange"
  >
    <TaskForm
      v-if="modelValue"
      :initial="initial"
      :submit-text="submitText"
      :loading="loading"
      :lock-structure="lockStructure"
      @submit="$emit('submit', $event)"
      @dirty="dirty = $event"
    />
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import type { TaskCreatePayload, TaskInfo } from '@/api/task'
import TaskForm from '@/components/tasks/TaskForm.vue'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    title: string
    initial?: TaskInfo | null
    submitText?: string
    loading?: boolean
    lockStructure?: boolean
  }>(),
  { initial: null, submitText: '保存', loading: false, lockStructure: false }
)
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  submit: [payload: TaskCreatePayload]
}>()

function onVisibleChange(value: boolean) {
  emit('update:modelValue', value)
}

/** 关闭前未保存提示：编辑中误点遮罩/关闭按钮时确认 */
const dirty = ref(false)
watch(
  () => props.modelValue,
  (open) => {
    if (open) dirty.value = false
  }
)
async function beforeClose(done: () => void) {
  if (!dirty.value) {
    done()
    return
  }
  try {
    await ElMessageBox.confirm('表单有未保存的修改，确定放弃并关闭吗？', '放弃修改', {
      type: 'warning',
      confirmButtonText: '放弃修改',
      cancelButtonText: '继续编辑'
    })
    done()
  } catch {
    // 继续编辑
  }
}
</script>
