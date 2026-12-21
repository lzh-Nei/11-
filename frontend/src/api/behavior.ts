import { useAuthStore } from '@/stores/auth'

/** 埋点事件类型（与后端 BehaviorEventService 白名单一致） */
export type BehaviorEventType =
  | 'PAGE_VIEW'
  | 'SEARCH'
  | 'SEARCH_CLICK'
  | 'TASK_VIEW'
  | 'SUBMISSION_VIEW'
  | 'EVALUATION_VIEW'
  | 'SUBMIT'
  | 'RECOMMEND_IMPRESSION'
  | 'RECOMMEND_CLICK'

export type BehaviorObjectType = 'task' | 'submission' | 'evaluation' | 'user' | 'keyword' | 'none'

/** 单条埋点载荷（clientEventId 由前端生成保证幂等） */
export interface BehaviorEventPayload {
  clientEventId: string
  eventType: BehaviorEventType
  scene: string
  objectType?: BehaviorObjectType
  objectId?: number | null
  keyword?: string | null
  occurTime: string
  extra?: Record<string, unknown>
}

/** 网络异常、服务端暂时不可用和写入失败允许重试，明确拒绝的请求不重试。 */
export async function postBehaviorBatch(
  events: BehaviorEventPayload[],
  keepalive = false
): Promise<boolean> {
  const token = useAuthStore().accessToken
  if (!token || !events.length) return true
  const controller = new AbortController()
  const deadline = window.setTimeout(() => controller.abort(), 8000)
  try {
    const response = await fetch('/api/behavior/batch', {
      method: 'POST', keepalive, signal: controller.signal,
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ events })
    })
    if (!response.ok) return response.status < 500
    const body = await response.json()
    return !body.data?.retryable
  } catch {
    return false
  } finally {
    window.clearTimeout(deadline)
  }
}
