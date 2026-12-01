<template>
  <!-- UC-18 提交详情抽屉：解析/评价状态 + 统一流式下载 + 提取文本预览 -->
  <el-drawer
    :model-value="modelValue"
    title="提交详情"
    size="min(560px, 96vw)"
    @update:model-value="(visible: boolean) => emit('update:modelValue', visible)"
  >
    <AppSkeleton v-if="loading" :rows="3" :row-height="56" />
    <ErrorState v-else-if="error" title="详情加载失败" :message="error" @retry="load" />
    <template v-else-if="detail">
      <el-descriptions :column="2" border>
        <el-descriptions-item label="文件名" :span="2">
          <FileLink :name="detail.fileName" :size="detail.fileSize" @download="download" />
        </el-descriptions-item>
        <el-descriptions-item label="版本">v{{ detail.versionNo }}</el-descriptions-item>
        <el-descriptions-item label="类型">{{ fileKind(detail.fileName) }}</el-descriptions-item>
        <el-descriptions-item label="文件处理">
          <StatusTag :status="detail.parseStatus" />
        </el-descriptions-item>
        <el-descriptions-item label="评分状态">
          <StatusTag :status="detail.evaluationStatus" />
        </el-descriptions-item>
      </el-descriptions>

      <div class="drawer-actions">
        <el-button type="primary" size="small" :loading="downloading" @click="download">
          下载原件
        </el-button>
      </div>

      <template v-if="detail.textPreview">
        <div class="preview-title">
          作业文本预览（共 {{ detail.textChars }} 字，最多展示前 2000 字）
        </div>
        <el-input type="textarea" :model-value="detail.textPreview" :rows="14" readonly />
      </template>
      <el-empty
        v-else
        description="暂无可预览的文本（文件仍在处理或处理失败）"
        :image-size="80"
      />
    </template>
    <el-empty v-else description="暂无提交详情" />
  </el-drawer>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { submissionApi, type SubmissionDetail } from '@/api/submission'
import { apiErrorMessage } from '@/utils/error'
import { saveBlob } from '@/utils/file'
import { toast } from '@/utils/toast'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import StatusTag from '@/components/ui/StatusTag.vue'
import FileLink from '@/components/ui/FileLink.vue'

const props = withDefaults(
  defineProps<{ modelValue: boolean; submissionId: number | null }>(),
  { submissionId: null }
)
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()

const loading = ref(false)
const downloading = ref(false)
const error = ref<string | null>(null)
const detail = ref<SubmissionDetail | null>(null)

function fileKind(name: string): string {
  const ext = name.split('.').pop()?.toUpperCase()
  return ext && ext !== name.toUpperCase() ? ext : '—'
}

async function load(): Promise<void> {
  if (!props.submissionId) return
  loading.value = true
  error.value = null
  detail.value = null
  try {
    detail.value = await submissionApi.detail(props.submissionId)
  } catch (e) {
    error.value = apiErrorMessage(e, '详情加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

async function download(): Promise<void> {
  if (!props.submissionId || !detail.value) return
  downloading.value = true
  try {
    const blob = await submissionApi.download(props.submissionId)
    saveBlob(blob, detail.value.fileName)
  } catch (e) {
    toast.error(apiErrorMessage(e, '下载失败'), '请稍后重试')
  } finally {
    downloading.value = false
  }
}

watch(
  () => [props.modelValue, props.submissionId] as const,
  ([visible, id]) => {
    if (visible && id) void load()
  },
  { immediate: true }
)
</script>

<style scoped>
.drawer-actions {
  margin: var(--aies-gap) 0;
}
.preview-title {
  margin-bottom: 8px;
  font-weight: 600;
  color: var(--aies-ink2);
}
</style>
