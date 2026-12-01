import { ref } from 'vue'
import { reportApi, type ReportOverview } from '@/api/report'
import { apiErrorMessage } from '@/utils/error'

/**
 * 分析面板共用的报表加载：教师走 /reports/overview，学生走 /reports/overview/me。
 * 带请求序号，切换模块后迟到的响应不会覆盖新结果。
 */
export function useReportOverview(role: 'STUDENT' | 'TEACHER') {
  const overview = ref<ReportOverview | null>(null)
  const loading = ref(false)
  const error = ref<string | null>(null)
  let seq = 0

  async function load() {
    const current = ++seq
    loading.value = true
    error.value = null
    try {
      const data =
        role === 'TEACHER' ? await reportApi.overview() : await reportApi.overviewMe()
      if (current !== seq) return
      overview.value = data
    } catch (e) {
      if (current !== seq) return
      error.value = apiErrorMessage(e, '分析数据加载失败，请稍后重试')
    } finally {
      if (current === seq) loading.value = false
    }
  }

  return { overview, loading, error, load }
}
