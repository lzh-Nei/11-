import request from './request'
import type { SubmissionVO } from './submission'
import { useAuthStore } from '@/stores/auth'

const block = 512 * 1024
const base = '/submissions/parts'
interface State { ready: boolean; missing: number[] }
interface Manifest { hash: string; hashes: string[]; size: number }
export interface Transfer {
  loaded: number
  total: number
  status?: string
  parts?: string[]
  committing?: boolean
}
function slot(task: number) {
  return 'aies:parts:' + useAuthStore().me?.id + ':' + task
}
function remember(key: string, value?: Manifest) {
  try {
    if (value) sessionStorage.setItem(key, JSON.stringify(value))
    else sessionStorage.removeItem(key)
  } catch { /* 仍可通过重选原文件恢复 */ }
}
export function clearPending(task: number) {
  remember(slot(task))
}
export async function pending(task: number) {
  try {
    const key = slot(task)
    const raw = sessionStorage.getItem(key)
    if (!raw) return ''
    const m = JSON.parse(raw) as Manifest
    const state = await request.post(base + '/init', m) as unknown as State
    const count = m.hashes.length - state.missing.length
    return '上次已校验 ' + count + '/' + m.hashes.length + ' 片，重选原文件即可继续，无需重传已校验分片。'
  } catch { return '' }
}
async function digest(blob: Blob) {
  const data = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer())
  return Array.from(new Uint8Array(data), n => n.toString(16).padStart(2, '0')).join('')
}

export async function transfer(taskId: number, file: File, report: (e: Transfer) => void, signal: AbortSignal) {
  const key = slot(taskId)
  const size = file.size
  const blobs = Array.from({ length: Math.ceil(size / block) }, (_, i) => file.slice(i * block, (i + 1) * block))
  const parts = blobs.map((): string => '等待')
  function progress(status: string, committing = false) {
    const loaded = blobs.reduce((n, blob, i) => n + (parts[i] === '完成' ? blob.size : 0), 0)
    report({ loaded, total: size, parts: parts.slice(), status, committing })
  }
  progress('正在计算 SHA-256')
  const hash = await digest(file)
  const hashes = await Promise.all(blobs.map(digest))
  signal.throwIfAborted()
  const manifest = { hash, size, hashes }
  remember(key, manifest)
  async function check(path: string) {
    for (let i = 0; ; i++) {
      try {
        return await request.post(base + path, manifest, { signal, timeout: 60000 }) as unknown as State
      } catch (error) {
        if (signal.aborted || i >= 2) throw error
        await new Promise(resolve => setTimeout(resolve, 500 * (i + 1)))
      }
    }
  }
  async function send(index: number) {
    const form = new FormData()
    form.append('file', blobs[index], 'part')
    const params = { hash, size, index, partHash: hashes[index] }
    for (let i = 0; ; i++) {
      signal.throwIfAborted()
      parts[index] = i ? '重试' : '传输'
      progress(i ? '重试分片 ' + (index + 1) : '正在上传')
      try {
        await request.post(base + '/chunk', form, { params, signal, timeout: 60000 })
        parts[index] = '完成'
        progress('分片已校验')
        return
      } catch (error) {
        if (signal.aborted || i >= 2) throw error
        await new Promise(resolve => setTimeout(resolve, 400 * (i + 1)))
      }
    }
  }
  let state = await check('/init')
  const instant = state.ready
  for (let round = 0; !state.ready && round < 3; round++) {
    const queue = state.missing.slice()
    parts.forEach((_, i) => { parts[i] = queue.includes(i) ? (round ? '补传' : '等待') : '完成' })
    progress(round ? '检测到损坏或缺失分片，正在补传' : '已恢复服务端进度')
    const workers = Array.from({ length: 3 }, async () => {
      while (queue.length) await send(queue.shift()!)
    })
    const results = await Promise.allSettled(workers)
    for (const result of results) if (result.status === 'rejected') throw result.reason
    progress('按序合并并校验整文件')
    state = await check('/complete')
  }
  if (!state.ready) throw new Error('部分分片仍未通过校验，请继续上传')
  signal.throwIfAborted()
  parts.fill('完成')
  progress(instant ? '秒传命中，正在提交' : '校验通过，正在提交', true)
  // 最终写业务记录只调用一次，网络结果不明确时不自动重试。
  const params = { taskId, hash, size, name: file.name, mime: file.type }
  const result = await request.post(base + '/submit', null, { params, timeout: 120000 }) as unknown as SubmissionVO
  remember(key)
  return result
}
