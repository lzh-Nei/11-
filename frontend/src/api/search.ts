import request from './request'

/** 搜索实体类型（与后端 /api/search 的 type 取值一致） */
export type SearchEntityType = 'task' | 'submission' | 'evaluation' | 'user'
export type SearchType = 'all' | SearchEntityType

/** 单条搜索结果（契约见后端 SearchHit） */
export interface SearchHit {
  id: string
  type: SearchEntityType
  title: string
  snippet: string
  url: string
  score: number
  meta?: Record<string, unknown>
}

/** 分页结果：nextCursor 为 search_after 游标，null 表示没有下一页 */
export interface SearchPage {
  records: SearchHit[]
  total: number
  nextCursor: string | null
  tookMs: number
  engine: string
}

/** 下拉联想项 */
export interface SearchSuggestion {
  text: string
  type: SearchEntityType
  count: number
  url: string
}

export interface SuggestPage {
  records: SearchSuggestion[]
  tookMs: number
  engine: string
}

export interface SearchParams {
  q: string
  type?: SearchType
  size?: number
  cursor?: string | null
}

export const searchApi = {
  /** 全文检索（BM25 排序 + search_after 游标分页） */
  async search(params: SearchParams): Promise<SearchPage> {
    const query: Record<string, unknown> = {
      q: params.q,
      type: params.type ?? 'all',
      size: params.size ?? 20
    }
    if (params.cursor) query.cursor = params.cursor
    return (await request.get('/search', { params: query })) as unknown as SearchPage
  },
  /** 下拉联想（输入 ≥1 字符触发，前端做 300ms 防抖） */
  async suggest(q: string, limit = 8): Promise<SuggestPage> {
    return (await request.get('/search/suggest', {
      params: { q, limit }
    })) as unknown as SuggestPage
  }
}
