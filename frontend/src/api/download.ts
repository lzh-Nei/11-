import { fetchBlob } from './request'

/* 文件下载（DownloadController 真身：D-02 流式直下，签名 URL 由服务端 302 下发） */

export const downloadApi = {
  /** D-02 文件直下（支持 Range 断点续传）：二进制链路不经 axios 拦截器，返回文件 Blob */
  async direct(fileId: string): Promise<Blob> {
    return await fetchBlob(`/api/download/${fileId}`)
  }
}
