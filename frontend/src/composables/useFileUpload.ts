import { onBeforeUnmount, ref } from 'vue'
import { submissionApi, type SubmissionVO } from '@/api/submission'
import { toast } from '@/utils/toast'

/** 作业上传白名单与上限（后端 S-07 二次校验兜底） */
const ALLOWED_EXT = ['docx', 'pdf', 'png', 'jpg', 'jpeg'] as const
const MAX_BYTES = 20 * 1024 * 1024

/** 前端预校验：返回错误文案，合法返回 null */
function validateFile(raw: File): string | null {
  const ext = raw.name.split('.').pop()?.toLowerCase() ?? ''
  if (!(ALLOWED_EXT as readonly string[]).includes(ext)) {
    return '格式不支持（仅 DOCX、PDF、PNG、JPG、JPEG），请转标准格式后重试'
  }
  if (raw.size > MAX_BYTES) return '文件超过 20MB 上限'
  return null
}

/** 上传状态机：选文件 → 进度/速度 → 取消/失败重试 → 提交 */
export function useFileUpload() {
  const file = ref<File | null>(null)
  const uploading = ref(false)
  const failed = ref(false)
  const percent = ref(0)
  const sentBytes = ref(0)
  const speed = ref(0)

  let speedTimer: number | undefined
  let lastLoaded = 0
  let controller: AbortController | null = null
  let canceled = false

  function clearTimer(): void {
    if (speedTimer !== undefined) {
      window.clearInterval(speedTimer)
      speedTimer = undefined
    }
  }

  function trackProgress(event: { loaded: number; total?: number }): void {
    sentBytes.value = event.loaded
    if (event.total) percent.value = Math.round((event.loaded / event.total) * 100)
  }

  function pick(raw: File): boolean {
    const reason = validateFile(raw)
    if (reason) {
      toast.error(reason)
      return false
    }
    file.value = raw
    uploading.value = false
    failed.value = false
    percent.value = 0
    sentBytes.value = 0
    speed.value = 0
    return true
  }

  async function submit(taskId: number): Promise<SubmissionVO | null> {
    if (!file.value || uploading.value) return null
    uploading.value = true
    failed.value = false
    canceled = false
    lastLoaded = 0
    controller = new AbortController()
    speedTimer = window.setInterval(() => {
      speed.value = Math.max(0, sentBytes.value - lastLoaded)
      lastLoaded = sentBytes.value
    }, 1000)
    try {
      const vo = await submissionApi.submit(taskId, file.value, trackProgress, controller.signal)
      toast.success(`提交成功：已生成第 v${vo.versionNo} 版，系统正在检查评分`)
      percent.value = 100
      file.value = null
      return vo
    } catch (error) {
      if (canceled || (error as { code?: string })?.code === 'ERR_CANCELED') {
        return null
      }
      failed.value = true
      toast.error((error as { message?: string })?.message || '提交失败', '请重试')
      return null
    } finally {
      uploading.value = false
      clearTimer()
      controller = null
    }
  }

  function cancel(): void {
    canceled = true
    controller?.abort()
    clearTimer()
    uploading.value = false
    failed.value = false
    file.value = null
    percent.value = 0
    sentBytes.value = 0
    speed.value = 0
    toast.warning('已取消本次上传')
  }

  function reset(): void {
    clearTimer()
    uploading.value = false
    failed.value = false
    file.value = null
    percent.value = 0
    sentBytes.value = 0
    speed.value = 0
  }

  onBeforeUnmount(() => {
    controller?.abort()
    clearTimer()
  })

  return { file, uploading, failed, percent, sentBytes, speed, pick, submit, cancel, reset }
}
