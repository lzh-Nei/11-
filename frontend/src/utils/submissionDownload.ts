import { submissionApi } from '@/api/submission'
import { saveBlob } from '@/utils/file'

/** 已获得原始文件名时直接流式下载，无需重复查询文件元数据。 */
export async function downloadSubmissionFile(id: number, fileName: string): Promise<void> {
  const blob = await submissionApi.download(id)
  saveBlob(blob, fileName)
}
