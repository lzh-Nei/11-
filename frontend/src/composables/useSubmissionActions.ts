import { ElMessageBox } from 'element-plus'
import { submissionApi, type SubmissionMine } from '@/api/submission'
import { evaluationApi } from '@/api/evaluation'
import { saveBlob } from '@/utils/file'
import { apiErrorMessage, isForbidden } from '@/utils/error'
import { toast } from '@/utils/toast'

type AppealResult = Awaited<ReturnType<typeof evaluationApi.appeal>>

/** 学生端提交相关动作：取消提交 / 申请复核 / 统一下载 */
export function useSubmissionActions() {
  async function cancelSubmission(
    row: SubmissionMine,
    done?: () => void | Promise<void>
  ): Promise<void> {
    try {
      await ElMessageBox.confirm(
        `确定取消「${row.fileName}」这次提交吗？取消后该记录将不再进入教师评价队列。`,
        '取消提交',
        { type: 'warning', confirmButtonText: '确认取消', cancelButtonText: '保留' }
      )
    } catch {
      return
    }
    try {
      await submissionApi.cancel(row.id)
      toast.success('本次提交已取消')
      await done?.()
    } catch (error) {
      toast.error(apiErrorMessage(error, '取消失败'), '请稍后重试')
    }
  }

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
      const blob = await submissionApi.download(id)
      saveBlob(blob, fileName)
    } catch (error) {
      toast.error(apiErrorMessage(error, '下载失败'), '请稍后重试')
    }
  }

  return { cancelSubmission, appealEvaluation, downloadSubmission }
}
