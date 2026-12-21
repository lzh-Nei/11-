import request from './request'

/** 推荐场景（与后端 RecommendService 一致） */
export type RecommendScene = 'student_home' | 'task_detail' | 'search_empty'

/** 推荐项：前端只展示 title/subtitle/reason，排序由服务端决定 */
export interface RecommendItem {
  objectType: 'task'
  objectId: number
  title: string
  subtitle: string
  url: string
  reason: string
  reasonCode: string
}

export interface RecommendResult {
  scene: string
  generatedAt: string
  cached: boolean
  items: RecommendItem[]
}

export interface RecommendParams {
  scene: RecommendScene
  objectId?: number
  q?: string
  limit?: number
}

export interface MyFeatures {
  activity: number
  views: number
  searches: number
  impressions: number
  clicks: number
  ctr: number
}

export const recommendApi = {
  async myFeatures(): Promise<MyFeatures> {
    return (await request.get('/recommend/features/me')) as unknown as MyFeatures
  },
  /** 规则推荐：items 为空表示无推荐，前端整块隐藏 */
  async get(params: RecommendParams): Promise<RecommendResult> {
    return (await request.get('/recommend', { params })) as unknown as RecommendResult
  }
}
