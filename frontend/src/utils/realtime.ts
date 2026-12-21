import { ref } from 'vue'
import { getSessionTokens } from '@/utils/authSession'

/** WebSocket 实时事件（当前仅评价状态；保留 type 供后续任务/公告扩展） */
export interface RealtimeEvent {
  type: string
  data?: unknown
  ts?: number
}

export const realtimeConnected = ref(false)
export const realtimeState = ref('未连接')
let authRetry = false
const seen = new Set<string>()

type Listener = (event: RealtimeEvent) => void
const listeners = new Set<Listener>()

let socket: WebSocket | null = null
let heartbeatTimer: number | undefined
let reconnectTimer: number | undefined
let reconnectAttempts = 0
let lastPongAt = 0
let connectDeadline: number | undefined
let stopped = true

/** 订阅实时事件，返回取消订阅函数 */
export function onRealtimeEvent(handler: Listener): () => void {
  listeners.add(handler)
  return () => listeners.delete(handler)
}

export function startRealtime(): void {
  const refreshing = authRetry && !stopped
  stopRealtime()
  authRetry = refreshing
  const { accessToken } = getSessionTokens()
  if (!accessToken) {
    return
  }
  realtimeState.value = "连接中"
  stopped = false
  reconnectAttempts = 0
  connect()
}

export function stopRealtime(): void {
  authRetry = false
  seen.clear()
  realtimeState.value = "未连接"
  stopped = true
  realtimeConnected.value = false
  stopHeartbeat()
  if (reconnectTimer !== undefined) {
    window.clearTimeout(reconnectTimer)
    reconnectTimer = undefined
  }
  if (socket) {
    socket.onclose = null
    socket.close()
    socket = null
  }
}

function connect(): void {
  if (stopped) return
  const { accessToken } = getSessionTokens()
  if (!accessToken) {
    return
  }
  const protocol = window.location.protocol === 'https:' ? 'wss' : 'ws'
  const url = `${protocol}://${window.location.host}/ws?token=${encodeURIComponent(accessToken)}`
  const ws = new WebSocket(url)
  socket = ws
  connectDeadline = window.setTimeout(() => retire(ws), 12000)

  ws.onopen = () => {
    if (socket !== ws) return
    lastPongAt = Date.now()
    heartbeatTimer = window.setInterval(() => {
      if (socket !== ws) return
      if (ws.readyState !== WebSocket.OPEN || Date.now() - lastPongAt > 25000) {
        retire(ws)
        return
      }
      ws.send(JSON.stringify({ type: 'ping' }))
    }, 10000)
    ws.send(JSON.stringify({ type: 'ping' }))
  }
  ws.onmessage = (message) => {
    if (socket !== ws) return
    try {
      const event = JSON.parse(message.data) as RealtimeEvent
      if (event.type === 'pong') {
        window.clearTimeout(connectDeadline)
        authRetry = false
        realtimeState.value = '实时在线'
        realtimeConnected.value = true
        reconnectAttempts = 0
        lastPongAt = Date.now()
        return
      }
      if (event.type === 'connected') return
      if (event.type === 'chat.message' || event.type === 'chat.group.message') {
        const id = (event.data as { id?: number })?.id
        if (!id) return
        const key = event.type + ':' + id
        if (seen.has(key)) return
        seen.add(key)
        if (seen.size > 1000) seen.delete(seen.values().next().value!)
      }
      listeners.forEach((listener) => {
        try {
          listener(event)
        } catch {
          // 单个订阅者异常不影响其他页面
        }
      })
    } catch {
      // 非 JSON 服务端消息忽略
    }
  }
  ws.onclose = async (e) => {
    if (socket !== ws) return
    if (e.code !== 1008 && e.code !== 1003) {
      retire(ws)
      return
    }
    socket = null
    realtimeConnected.value = false
    stopHeartbeat()
    realtimeState.value = '登录已失效，请重新登录'
    if (authRetry || stopped || !getSessionTokens().refreshToken) return
    authRetry = true
    try {
      const { refreshAccessToken } = await import('@/api/request')
      if (!stopped && getSessionTokens().accessToken === accessToken) await refreshAccessToken()
    } catch {
      if (!socket) realtimeState.value = '续期失败，请重新登录'
    }
  }
}

function retire(ws: WebSocket) {
  if (socket !== ws) return
  socket = null
  realtimeConnected.value = false
  stopHeartbeat()
  ws.onclose = ws.onerror = null
  ws.close()
  scheduleReconnect()
}

function scheduleReconnect(): void {
  if (stopped) return
  const delay = Math.min(30000, 1000 * 2 ** Math.min(reconnectAttempts, 5))
  reconnectAttempts += 1
  const wait = Math.round(delay * (0.75 + Math.random() * 0.25))
  realtimeState.value = '连接中断，' + Math.ceil(wait / 1000) + ' 秒后重试'
  reconnectTimer = window.setTimeout(connect, wait)
}

function stopHeartbeat(): void {
  window.clearTimeout(connectDeadline)
  if (heartbeatTimer !== undefined) {
    window.clearInterval(heartbeatTimer)
    heartbeatTimer = undefined
  }
}
