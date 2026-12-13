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

/**
 * 批量上报埋点。
 *
 * <p>刻意不用 axios：页面切后台时需要用 fetch keepalive 把队列送出，
 * 且遥测失败必须静默——不弹提示、不重试、不影响任何业务操作。</p>
 */
export async function postBehaviorBatch(
  events: BehaviorEventPayload[],
  keepalive = false
): Promise<void> {
  if (!events.length) return
  const auth = useAuthStore()
  if (!auth.accessToken) return
  try {
    await fetch('/api/behavior/batch', {
      method: 'POST',
      keepalive,
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${auth.accessToken}`
      },
      body: JSON.stringify({ events })
    })
  } catch {
    // 遥测失败静默丢弃
  }
}
