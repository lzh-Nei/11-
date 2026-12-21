import { useAuthStore } from '@/stores/auth'
import {
  postBehaviorBatch,
  type BehaviorEventPayload,
  type BehaviorEventType,
  type BehaviorObjectType
} from '@/api/behavior'

/** 队列满即冲刷 */
const MAX_BATCH = 10
/** 定时冲刷间隔 */
const FLUSH_MS = 3000

const queue: BehaviorEventPayload[] = []
let owner: number | undefined
let timer: ReturnType<typeof setTimeout> | null = null
let flushing = false

/** 全局开关：localStorage 设为 1 可临时关闭埋点（排查问题用） */
function enabled(): boolean {
  return localStorage.getItem('aies.track.disabled') !== '1'
}

/** 本地时间 ISO（后端按 LocalDateTime 解析，不能带时区后缀） */
function localIsoNow(): string {
  const d = new Date()
  const pad = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T` +
    `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

async function flush(keepalive = false): Promise<void> {
  if (flushing || queue.length === 0) return
  const batch = queue.splice(0, MAX_BATCH)
  flushing = true
  try {
    const account = owner
    for (const delay of [0, 800, 2400]) {
      if (delay) await new Promise(resolve => window.setTimeout(resolve, delay))
      if (!account || account !== useAuthStore().me?.id) break
      if (await postBehaviorBatch(batch, keepalive)) break
    }
  } finally {
    flushing = false
  }
  if (queue.length >= MAX_BATCH) void flush()
  else if (queue.length) schedule()
}

function schedule(): void {
  if (timer) return
  timer = setTimeout(() => {
    timer = null
    void flush()
  }, FLUSH_MS)
}

/** 页面进入后台时强制冲刷（keepalive 保证请求不被中断） */
window.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'hidden') void flush(true)
})

export interface TrackInput {
  eventType: BehaviorEventType
  scene: string
  objectType?: BehaviorObjectType
  objectId?: number | null
  keyword?: string | null
  extra?: Record<string, unknown>
}

/** 幂等 ID：优先 crypto.randomUUID（HTTPS/localhost），局域网 http 下退化为时间戳随机串 */
function uuid(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
}

/** 记录一条行为事件（入队后按批冲刷，永不抛错） */
export function track(input: TrackInput): void {
  if (!enabled()) return
  const id = useAuthStore().me?.id
  if (!id) return
  if (owner !== id) {
    queue.length = 0
    owner = id
  }
  if (queue.length >= 200) queue.shift()
  queue.push({
    clientEventId: uuid(),
    eventType: input.eventType,
    scene: input.scene,
    objectType: input.objectType ?? 'none',
    objectId: input.objectId ?? null,
    keyword: input.keyword ?? null,
    occurTime: localIsoNow(),
    extra: input.extra
  })
  if (queue.length >= MAX_BATCH) {
    void flush()
  } else {
    schedule()
  }
}

/** 场景来源（路由名优先，回退路径）→ 合法场景标识（小写字母开头，仅小写/数字/下划线，≤32） */
export function pathScene(path: string): string {
  const raw = path.replace(/^\/+/, '').replace(/[^a-zA-Z0-9_]+/g, '_').toLowerCase()
  const normalized = raw.length ? raw : 'root'
  const safe = /^[a-z]/.test(normalized) ? normalized : `p_${normalized}`
  return safe.slice(0, 32)
}
