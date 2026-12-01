/** 接口错误统一解析：拦截器 reject 的业务包络（{code,message}）或 axios Error 均可处理 */
interface ApiErrorShape {
  code?: number
  message?: string
  response?: {
    status?: number
    data?: { code?: number; message?: string }
  }
}

function shapeOf(error: unknown): ApiErrorShape {
  return (error ?? {}) as ApiErrorShape
}

/** 业务码优先，其次 HTTP 状态码 */
export function apiErrorCode(error: unknown): number | null {
  const err = shapeOf(error)
  if (typeof err.code === 'number') return err.code
  if (typeof err.response?.data?.code === 'number') return err.response.data.code
  if (typeof err.response?.status === 'number') return err.response.status
  return null
}

/** 后端 message 优先，缺失时回落调用方文案 */
export function apiErrorMessage(error: unknown, fallback: string): string {
  const err = shapeOf(error)
  return err.message || err.response?.data?.message || fallback
}

/** 无权/不可见：HTTP 403、业务 40301、IDOR 同形 40400 */
export function isForbidden(error: unknown): boolean {
  const code = apiErrorCode(error)
  return code === 403 || code === 40301 || code === 40400
}
