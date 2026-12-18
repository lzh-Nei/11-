import type { PageResult } from '@/api/task'

const PAGE_SIZE = 100

/** 分页接口逐页加载，用首批总数作为本次查询范围；重复主键仅保留一次。 */
export async function fetchAllPages<T>(
  fetchPage: (page: number, size: number) => Promise<PageResult<T>>,
  keyOf: (row: T) => number
): Promise<T[]> {
  const rows = new Map<number, T>()
  let lastPage = 1
  for (let page = 1; page <= lastPage; page++) {
    const result = await fetchPage(page, PAGE_SIZE)
    if (result.current !== page || result.size <= 0) {
      throw new Error('分页接口返回了无效的页码或每页条数')
    }
    const pageCount = Math.ceil(result.total / result.size)
    lastPage = page === 1 ? pageCount : Math.min(lastPage, pageCount)
    for (const row of result.records) rows.set(keyOf(row), row)
    if (!result.records.length) break
  }
  return [...rows.values()]
}
