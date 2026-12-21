import { evaluationApi } from '@/api/evaluation'
import { downloadSubmissionFile } from '@/utils/submissionDownload'
import { apiErrorMessage, isForbidden } from '@/utils/error'
import { toast } from '@/utils/toast'

type AppealResult = Awaited<ReturnType<typeof evaluationApi.appeal>>

/** 学生端提交相关动作：申请复核 / 统一下载 */
export function useSubmissionActions() {
  /** 返回 null 表示未提交或提交失败（toast 已提示） */
  async function appealEvaluation(
    evaluationId: number,
    reason: string
  ): Promise<AppealResult | null> {
    try {
      const result = await evaluationApi.appeal(evaluationId, reason.trim())
      toast.success(
        result.assignedTeacherName
          ? `申诉已提交，已改派 ${result.assignedTeacherName} 老师复评`
          : '申诉已提交，等待其他教师复评'
      )
      return result
    } catch (error) {
      toast.error(
        isForbidden(error) ? '无权申诉该评价' : apiErrorMessage(error, '申诉提交失败'),
        '请稍后重试'
      )
      return null
    }
  }

  /** 列表/详情统一走同源流式 Blob 下载 */
  async function downloadSubmission(id: number, fileName: string): Promise<void> {
    try {
      await downloadSubmissionFile(id, fileName)
    } catch (error) {
      toast.error(apiErrorMessage(error, '下载失败'), '请稍后重试')
    }
  }

  return { appealEvaluation, downloadSubmission }
}
