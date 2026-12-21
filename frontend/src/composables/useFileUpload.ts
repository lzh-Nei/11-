import { onBeforeUnmount, ref } from 'vue'
import { submissionApi, type SubmissionVO } from '@/api/submission'
import { transfer, type Transfer } from '@/api/parts'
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
  if (!raw.size) return "不能上传空文件"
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

  const paused = ref(false)
  const committing = ref(false)
  const status = ref('')
  const parts = ref<string[]>([])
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
    if (uploading.value) return false
    paused.value = false
    parts.value = []
    status.value = ''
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
    paused.value = false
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
      const update = (e: Transfer) => {
        if (canceled) return
        trackProgress(e)
        status.value = e.status ?? ''
        parts.value = e.parts ?? []
        committing.value = !!e.committing
      }
      const vo = globalThis.crypto?.subtle
        ? await transfer(taskId, file.value, update, controller.signal)
        : await submissionApi.submit(taskId, file.value, trackProgress, controller.signal)
      toast.success(status.value.startsWith('秒传') ? '秒传成功，正在检查评分' : '提交成功，系统正在检查评分')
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
      committing.value = false
      controller = null
    }
  }

  function pause(): void {
    if (!controller || committing.value) return
    paused.value = true
    canceled = true
    controller.abort()
    status.value = '已暂停，已校验的分片可继续使用'
  }

  function cancel(): void {
    if (committing.value) return
    paused.value = false
    parts.value = []
    status.value = ''
    canceled = true
    controller?.abort()
    clearTimer()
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

  return { paused, committing, status, parts, pause, file, uploading, failed, percent, sentBytes, speed, pick, submit, cancel, reset }
}
