<template>
  <!-- 在线聊天（V20/V22）：班级群聊 + 学生 ↔ 任课教师、管理员 ↔ 全部教师一对一，历史走 REST，新消息走 /ws -->
  <div class="chat-page">
    <aside class="contacts">
      <header class="contacts-head">
        <div class="head-row">
          <h2>消息</h2>
          <small role="status" :style="{ color: realtimeConnected ? '#147656' : '#a25212' }">
            {{ catchingUp ? '正在补收消息' : realtimeState }}
          </small>
          <button type="button" class="refresh" :disabled="loadingContacts" @click="refreshConversations">
            {{ loadingContacts ? '刷新中…' : '刷新' }}
          </button>
        </div>
        <span class="hint">{{ hintText }}</span>
      </header>
      <div v-if="loadingContacts" class="empty">加载中…</div>
      <div v-else-if="listError" class="empty">
        {{ listError }}
        <button type="button" class="retry" @click="loadConversations()">重新加载</button>
      </div>
      <div v-else-if="!conversations.length" class="empty">暂无可聊天会话</div>
      <template v-else>
        <button
          v-for="item in conversations"
          :key="item.key"
          class="contact"
          :class="{ active: item.key === activeKey }"
          @click="open(item)"
        >
          <span class="avatar" :class="{ group: item.kind === 'group' }">{{ initial(item.title) }}</span>
          <span class="contact-meta">
            <span class="contact-name">
              {{ item.title }}
              <i>{{ item.subtitle }}</i>
            </span>
            <span class="contact-preview">{{ item.preview }}</span>
          </span>
          <span class="contact-right">
            <time>{{ shortTime(item.lastTime) }}</time>
            <b v-if="item.unread > 0" class="unread">
              {{ item.unread > 99 ? '99+' : item.unread }}
            </b>
          </span>
          <span
            v-if="item.kind === 'peer'"
            class="online-dot"
            :class="{ on: item.online }"
            :title="item.online ? '在线' : '离线'"
          />
        </button>
      </template>
    </aside>

    <section class="panel">
      <template v-if="activeConversation">
        <header class="panel-head">
          <b>{{ activeConversation.title }}</b>
          <span v-if="activeConversation.kind === 'group'" class="status">
            {{ groupStatusText }}
          </span>
          <el-button v-if="activeConversation.kind === 'group'" size="small"
            :loading="membersLoading" @click="showMembers(activeConversation.id)">群成员</el-button>
          <span v-else class="status" :class="{ on: activeConversation.online }">
            {{ activeConversation.online ? '在线' : '离线' }}
          </span>
        </header>

        <div ref="scrollRef" class="message-list" @scroll="onScroll">
          <div v-if="messagesError && !messages.length" class="empty">
            {{ messagesError }}
            <button type="button" class="retry" @click="loadMessages">重新加载</button>
          </div>
          <button
            v-else-if="hasMore"
            class="load-more"
            :disabled="loadingMessages"
            @click="loadMore"
          >
            加载更早消息
          </button>
          <p v-if="!messages.length && !loadingMessages && !messagesError" class="empty">
            还没有消息，打个招呼吧
          </p>
          <div
            v-for="message in messages"
            :key="message.id"
            class="message-row"
            :class="{ mine: message.senderId === myId }"
          >
            <span
              v-if="activeConversation.kind === 'group' && message.senderId !== myId"
              class="sender"
            >
              {{ message.senderName || '同学' }}
            </span>
            <div class="bubble">{{ message.content }}</div>
            <time>{{ shortTime(message.createTime) }}</time>
          </div>
        </div>

        <button v-if="showScrollButton" type="button" class="to-bottom" @click="scrollToBottom">
          回到底部 ↓
        </button>

        <form class="composer" @submit.prevent="send">
          <textarea
            v-model="draft"
            maxlength="1000"
            rows="2"
            :placeholder="composerPlaceholder"
            @keydown.enter.exact.prevent="send"
          />
          <div class="composer-side">
            <small v-if="sendError" class="send-error retry-send" @click="send">{{ sendError }}，点击重试</small>
            <small v-else>{{ draft.length }}/1000</small>
            <button type="submit" :disabled="!draft.trim() || sending">
              {{ sending ? '发送中…' : '发送' }}
            </button>
          </div>
        </form>
      </template>
      <div v-else class="empty big">选择左侧会话开始聊天</div>
    </section>
    <el-dialog v-model="membersOpen" title="班级群成员" width="min(440px, 90vw)">
      <p v-if="!members.length">暂无可私聊的成员</p>
      <div v-for="member in members" :key="member.key" class="group-member">
        <span>{{ member.title }} · {{ member.subtitle }}</span>
        <el-button size="small" @click="membersOpen = false; open(member)">发起私聊</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  chatApi,
  type ChatContact,
  type ChatGroup,
  type ChatGroupMessage,
  type ChatMessage
} from '@/api/chat'
import { onRealtimeEvent, realtimeConnected, realtimeState, type RealtimeEvent } from '@/utils/realtime'
import { roleLabel } from '@/constants/admin'
import { useAuthStore } from '@/stores/auth'
import { useChatStore } from '@/stores/chat'

const PAGE_SIZE = 30
/** 在线状态无服务端事件，靠定时拉取会话列表刷新（60s）+ 窗口聚焦/WS 重连即时刷新 */
const CONTACTS_REFRESH_MS = 60000

type ConversationKind = 'peer' | 'group'

/** 会话列表统一视图：一对一与班级群共用一套渲染，属性按 kind 取值 */
interface Conversation {
  key: string
  kind: ConversationKind
  id: number
  title: string
  subtitle: string
  preview: string
  lastTime: string | null
  online: boolean
  unread: number
  memberCount: number
  teacherName: string | null
}

/** 消息列表统一视图：一对一无发言人姓名，群消息展示发言人 */
interface DisplayMessage {
  id: number
  senderId: number
  senderName: string
  content: string
  createTime: string
}

const auth = useAuthStore()
const chatStore = useChatStore()
const groups = ref<ChatGroup[]>([])
const contacts = ref<ChatContact[]>([])
const messages = ref<DisplayMessage[]>([])
const activeKey = ref('')
const draft = ref('')
const loadingContacts = ref(false)
const loadingMessages = ref(false)
const sending = ref(false)
const hasMore = ref(false)
const listError = ref<string | null>(null)
const messagesError = ref<string | null>(null)
const sendError = ref<string | null>(null)
const scrollRef = ref<HTMLElement | null>(null)
const showScrollButton = ref(false)

const myId = computed(() => auth.me?.id ?? 0)
const hintText = computed(() => {
  if (auth.role === 'ADMIN') return '与全部教师一对一沟通'
  if (auth.role === 'TEACHER') return '班级群聊 + 与班级学生、管理员沟通'
  return '班级群聊与私聊'
})
const composerPlaceholder = computed(() =>
  activeConversation.value?.kind === 'group' ? '在班级群里说点什么…' : '输入消息，Enter 发送，Shift + Enter 换行'
)

/** 会话列表：班级群优先，其次按最后消息时间倒序 */
const conversations = computed<Conversation[]>(() => {
  const groupItems = groups.value.map((group) => ({
    key: `group:${group.classId}`,
    kind: 'group' as const,
    id: group.classId,
    title: group.className,
    subtitle: `班级群聊 · ${group.memberCount} 人`,
    preview: group.lastContent
      ? `${group.lastSenderName ? `${group.lastSenderName}：` : ''}${group.lastContent}`
      : '暂无消息',
    lastTime: group.lastTime,
    online: false,
    unread: chatStore.unreadByClass[group.classId] ?? 0,
    memberCount: group.memberCount,
    teacherName: group.teacherName
  }))
  const peerItems = contacts.value.map((contact) => ({
    key: `peer:${contact.userId}`,
    kind: 'peer' as const,
    id: contact.userId,
    title: contact.realName,
    subtitle: roleLabel(contact.role),
    preview: contact.lastContent || '暂无消息',
    lastTime: contact.lastTime,
    online: contact.online,
    unread: chatStore.unreadByPeer[contact.userId] ?? 0,
    memberCount: 0,
    teacherName: null
  }))
  return [...groupItems, ...peerItems].sort(compareConversations)
})

const membersOpen = ref(false)
const membersLoading = ref(false)
const members = ref<Conversation[]>([])

async function showMembers(classId: number) {
  membersLoading.value = true
  try {
    const ids = new Set(await chatApi.groupMembers(classId))
    if (activeConversation.value?.key !== `group:${classId}`) return
    members.value = conversations.value.filter(item => item.kind === 'peer' && ids.has(item.id))
    membersOpen.value = true
  } catch {
    // 请求层显示失败原因。
  } finally {
    membersLoading.value = false
  }
}

const activeConversation = computed(
  () => conversations.value.find((item) => item.key === activeKey.value) ?? null
)
const groupStatusText = computed(() => {
  const current = activeConversation.value
  if (!current) return ''
  const teacher = current.teacherName ? ` · 教师 ${current.teacherName}` : ''
  return `${current.memberCount} 人${teacher}`
})

let unsubscribe: (() => void) | null = null
let contactsTimer: number | undefined
let disposed = false
/** 会话切换序号：异步响应回来时校验，防止旧会话数据覆盖新会话 */
let loadSeq = 0
let historyThrough = 0

function compareConversations(a: Conversation, b: Conversation): number {
  if (a.kind !== b.kind) return a.kind === 'group' ? -1 : 1
  const at = a.lastTime ? new Date(a.lastTime).getTime() : 0
  const bt = b.lastTime ? new Date(b.lastTime).getTime() : 0
  if (at !== bt) return bt - at
  return a.title.localeCompare(b.title, 'zh-CN')
}

async function loadConversations(silent = false): Promise<void> {
  if (!silent) loadingContacts.value = true
  listError.value = null
  try {
    const [groupRows, contactRows] = await Promise.all([chatApi.groups(), chatApi.contacts()])
    if (disposed) return
    groups.value = groupRows
    contacts.value = contactRows
    chatStore.syncContacts(contactRows)
    chatStore.syncGroups(groupRows)
    // 会话被移出可达范围（如调班）时关闭当前面板，避免看到失效会话
    if (activeKey.value && !conversations.value.some((item) => item.key === activeKey.value)) {
      activeKey.value = ''
      chatStore.setActive('')
      messages.value = []
      hasMore.value = false
    }
  } catch (e) {
    if (silent) return
    listError.value = (e as { message?: string })?.message || '会话列表加载失败，请稍后重试'
  } finally {
    if (!silent) loadingContacts.value = false
  }
}

function refreshConversations(): void {
  void loadConversations()
}

function draftKey(key: string): string {
  return `chat:draft:${key}`
}

/** 草稿按会话持久化：切换会话不丢失，发送成功后清空 */
function restoreDraft(key: string): string {
  try {
    return localStorage.getItem(draftKey(key)) ?? ''
  } catch {
    return ''
  }
}

watch(draft, (value) => {
  if (!activeKey.value) return
  try {
    if (value) localStorage.setItem(draftKey(activeKey.value), value)
    else localStorage.removeItem(draftKey(activeKey.value))
  } catch {
    // 隐私模式/配额不足时静默降级为仅内存草稿
  }
})

async function open(conversation: Conversation): Promise<void> {
  if (activeKey.value === conversation.key) return
  historyThrough = 0
  activeKey.value = conversation.key
  chatStore.setActive(conversation.key)
  messages.value = []
  hasMore.value = false
  messagesError.value = null
  sendError.value = null
  draft.value = restoreDraft(conversation.key)
  showScrollButton.value = false
  loadSeq += 1
  await loadMessages()
  // 仅在历史加载成功后推进已读。
}

async function loadMessages(): Promise<void> {
  const conversation = activeConversation.value
  if (!conversation) return
  const key = conversation.key
  const seq = ++loadSeq
  loadingMessages.value = true
  messagesError.value = null
  try {
    const rows =
      conversation.kind === 'group'
        ? (await chatApi.groupMessages(conversation.id, undefined, PAGE_SIZE)).map(toDisplayGroup)
        : (await chatApi.messages(conversation.id, undefined, PAGE_SIZE)).map(toDisplayPeer)
    // 响应前校验会话未切换，避免旧响应覆盖新会话
    if (disposed || seq !== loadSeq || activeKey.value !== key) return
    mergeRows(rows)
    historyThrough = rows[rows.length - 1]?.id ?? 0
    hasMore.value = rows.length === PAGE_SIZE
    await scrollToBottom()
    if (!document.hidden && seq === loadSeq && activeKey.value === key) {
      loadingMessages.value = false
      await markRead(conversation.kind, conversation.id)
    }
  } catch (e) {
    if (seq !== loadSeq || activeKey.value !== key) return
    messagesError.value = (e as { message?: string })?.message || '消息加载失败，请稍后重试'
  } finally {
    if (seq === loadSeq) loadingMessages.value = false
  }
}

async function loadMore(): Promise<void> {
  const conversation = activeConversation.value
  if (!conversation || !messages.value.length || loadingMessages.value) return
  const key = conversation.key
  loadingMessages.value = true
  const container = scrollRef.value
  const oldHeight = container?.scrollHeight ?? 0
  try {
    const rows =
      conversation.kind === 'group'
        ? (await chatApi.groupMessages(conversation.id, messages.value[0].id, PAGE_SIZE)).map(
            toDisplayGroup
          )
        : (await chatApi.messages(conversation.id, messages.value[0].id, PAGE_SIZE)).map(
            toDisplayPeer
          )
    if (disposed || activeKey.value !== key) return
    mergeRows(rows)
    hasMore.value = rows.length === PAGE_SIZE
    await nextTick()
    if (container) {
      container.scrollTop = container.scrollHeight - oldHeight
    }
  } catch {
    // 全局拦截器已提示；保留当前已加载消息
  } finally {
    if (activeKey.value === key) loadingMessages.value = false
  }
}

async function markRead(kind: ConversationKind, id: number): Promise<void> {
  const through = messages.value[messages.value.length - 1]?.id
  if (!through || document.hidden || catchingUp.value || loadingMessages.value) return
  try {
    if (kind === 'group') {
      await chatApi.markGroupRead(id, through)
    } else {
      await chatApi.markRead(id, through)
    }
  } catch {
    // 已读失败不阻断会话打开：全局提示后由下次刷新纠正
    return
  }
  if (kind === 'group') chatStore.clearGroup(id)
  else chatStore.clearPeer(id)
}

async function send(): Promise<void> {
  const conversation = activeConversation.value
  const text = draft.value.trim()
  if (!conversation || !text || sending.value) return
  sending.value = true
  sendError.value = null
  try {
    const message =
      conversation.kind === 'group'
        ? toDisplayGroup(await chatApi.sendGroup(conversation.id, text))
        : toDisplayPeer(await chatApi.send(conversation.id, text))
    updatePreview(conversation, message)
    // 发送期间可能已切走会话：只更新预览，不污染新会话消息列表/输入框
    if (activeKey.value === conversation.key) {
      append(message)
      draft.value = ''
      await scrollToBottom()
    }
  } catch {
    // 全局拦截器已提示；保留草稿便于直接重试
    sendError.value = '发送失败'
  } finally {
    sending.value = false
  }
}

function append(message: DisplayMessage): void {
  if (messages.value.some((item) => item.id === message.id)) return
  messages.value.push(message)
  messages.value.sort((a, b) => a.id - b.id)
}

/** 左侧会话预览回写（最后消息 + 时间 + 群发言人） */
function updatePreview(conversation: Conversation, message: DisplayMessage): void {
  if (conversation.kind === 'group') {
    const group = groups.value.find((item) => item.classId === conversation.id)
    if (!group) return
    group.lastContent = message.content
    group.lastTime = message.createTime
    group.lastSenderName = message.senderName
    return
  }
  const contact = contacts.value.find((item) => item.userId === conversation.id)
  if (!contact) return
  contact.lastContent = message.content
  contact.lastTime = message.createTime
}

function onRealtime(event: RealtimeEvent): void {
  if (event.type === 'chat.message') {
    const message = event.data as ChatMessage
    if (!message?.id) return
    const mine = message.senderId === myId.value
    const peerId = mine ? message.receiverId : message.senderId
    const key = `peer:${peerId}`
    const contact = contacts.value.find((item) => item.userId === peerId)
    if (contact) {
      contact.lastContent = message.content
      contact.lastTime = message.createTime
    } else if (!mine) {
      void loadConversations(true)
    }
    if (activeKey.value !== key) return
    append(toDisplayPeer(message))
    if (!mine) void markRead('peer', peerId)
    void scrollToBottom()
    return
  }
  if (event.type !== 'chat.group.message') return
  const message = event.data as ChatGroupMessage
  if (!message?.id || !message.classId) return
  const key = `group:${message.classId}`
  const group = groups.value.find((item) => item.classId === message.classId)
  if (group) {
    group.lastContent = message.content
    group.lastTime = message.createTime
    group.lastSenderName = message.senderName
  } else if (message.senderId !== myId.value) {
    void loadConversations(true)
  }
  if (activeKey.value !== key) return
  append(toDisplayGroup(message))
  if (message.senderId !== myId.value) void markRead('group', message.classId)
  void scrollToBottom()
}

function toDisplayGroup(message: ChatGroupMessage): DisplayMessage {
  return {
    id: message.id,
    senderId: message.senderId,
    senderName: message.senderName,
    content: message.content,
    createTime: message.createTime
  }
}

function toDisplayPeer(message: ChatMessage): DisplayMessage {
  return {
    id: message.id,
    senderId: message.senderId,
    senderName: '',
    content: message.content,
    createTime: message.createTime
  }
}

async function scrollToBottom(): Promise<void> {
  await nextTick()
  const container = scrollRef.value
  if (container) container.scrollTop = container.scrollHeight
  showScrollButton.value = false
}

/** 离底超过 120px 时显示“回到底部”，避免新消息被顶出视野 */
function onScroll(): void {
  const container = scrollRef.value
  if (!container) return
  const distance = container.scrollHeight - container.scrollTop - container.clientHeight
  showScrollButton.value = distance > 120
}

function initial(name: string): string {
  return name ? name.slice(0, 1) : '?'
}

function shortTime(value: string | null): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const now = new Date()
  const sameDay = date.toDateString() === now.toDateString()
  const hh = String(date.getHours()).padStart(2, '0')
  const mm = String(date.getMinutes()).padStart(2, '0')
  if (sameDay) return `${hh}:${mm}`
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${month}-${day} ${hh}:${mm}`
}

/** 在线状态无服务端推送：定时 + 窗口聚焦 + WS 重连三路刷新 */
const catchingUp = ref(false)
function mergeRows(rows: DisplayMessage[]) {
  const map = new Map(messages.value.map(row => [row.id, row]))
  for (const row of rows) map.set(row.id, row)
  messages.value = Array.from(map.values()).sort((a, b) => a.id - b.id)
}

async function catchUp() {
  if (disposed || document.hidden || catchingUp.value) return
  const conversation = activeConversation.value
  const seq = loadSeq
  const previous = historyThrough
  catchingUp.value = true
  try {
    await loadConversations(true)
    if (!conversation || loadingMessages.value || messagesError.value) return
    const collected: DisplayMessage[] = []
    let before: number | undefined
    do {
      if (disposed || seq !== loadSeq || activeKey.value !== conversation.key) return
      const rows: DisplayMessage[] = conversation.kind === 'group'
        ? (await chatApi.groupMessages(conversation.id, before, PAGE_SIZE)).map(toDisplayGroup)
        : (await chatApi.messages(conversation.id, before, PAGE_SIZE)).map(toDisplayPeer)
      if (disposed || seq !== loadSeq || activeKey.value !== conversation.key) return
      collected.push(...rows)
      if (rows.length < PAGE_SIZE || rows[0].id <= previous || (before && rows[0].id >= before)) break
      before = rows[0].id
    } while (true)
    mergeRows(collected)
    historyThrough = Math.max(previous, ...collected.slice(0, PAGE_SIZE).map(row => row.id))
    if (collected.some(row => row.id > previous) && !showScrollButton.value) await scrollToBottom()
    catchingUp.value = false
    if (seq === loadSeq && activeKey.value === conversation.key) await markRead(conversation.kind, conversation.id)
  } catch {
    // 保留当前窗口，下一次聚焦、重连或定时刷新继续补收。
  } finally {
    catchingUp.value = false
  }
}

function onWindowFocus(): void {
  void catchUp()
}

watch(realtimeConnected, (connected) => {
  if (connected) void catchUp()
})

onMounted(async () => {
  unsubscribe = onRealtimeEvent(onRealtime)
  window.addEventListener('focus', onWindowFocus)
  contactsTimer = window.setInterval(onWindowFocus, CONTACTS_REFRESH_MS)
  await loadConversations()
  const first = conversations.value[0]
  if (first) await open(first)
})

onBeforeUnmount(() => {
  disposed = true
  unsubscribe?.()
  window.removeEventListener('focus', onWindowFocus)
  if (contactsTimer !== undefined) window.clearInterval(contactsTimer)
  chatStore.setActive('')
})
</script>

<style scoped>
.group-member { display: flex; justify-content: space-between; align-items: center; padding: 8px 0; }
.chat-page {
  display: flex;
  height: calc(100vh - 48px);
  min-height: 420px;
  background: var(--aies-surface);
}
.contacts {
  width: 288px;
  flex: none;
  border-right: 1px solid var(--aies-border);
  overflow-y: auto;
  background: var(--aies-surface);
}
.contacts-head {
  padding: 18px 16px 10px;
  border-bottom: 1px solid var(--aies-border);
}
.contacts-head h2 {
  margin: 0;
  font-size: 17px;
  color: var(--aies-ink);
}
.head-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.refresh,
.retry {
  border: 1px solid var(--aies-border);
  background: transparent;
  color: var(--aies-ink2);
  border-radius: 6px;
  font-size: 11.5px;
  padding: 4px 9px;
  font-family: inherit;
  cursor: pointer;
}
.refresh:hover,
.retry:hover {
  border-color: var(--aies-brand);
  color: var(--aies-brand);
}
.refresh:disabled {
  opacity: 0.55;
  cursor: default;
}
.retry {
  margin-left: 8px;
}
.hint {
  display: block;
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--aies-ink3);
}
.contact {
  position: relative;
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 14px;
  border: none;
  border-bottom: 1px solid var(--aies-border);
  background: transparent;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
}
.contact:hover {
  background: var(--aies-paper);
}
.contact.active {
  background: var(--aies-brand-soft, #f7ede6);
}
.avatar {
  width: 36px;
  height: 36px;
  flex: none;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: var(--aies-brand);
  color: #fff;
  font-size: 14px;
  font-weight: 600;
}
/* 班级群用方形圆角头像与一对一区分，仅视觉区分不改变信息结构 */
.avatar.group {
  border-radius: 10px;
}
.contact-meta {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.contact-name {
  font-size: 13.5px;
  color: var(--aies-ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.contact-name i {
  margin-left: 4px;
  font-style: normal;
  font-size: 10.5px;
  color: var(--aies-ink3);
}
.contact-preview {
  font-size: 12px;
  color: var(--aies-ink3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.contact-right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
  flex: none;
}
.contact-right time {
  font-size: 10.5px;
  color: var(--aies-ink3);
}
.unread {
  min-width: 17px;
  height: 17px;
  padding: 0 5px;
  border-radius: 9px;
  background: var(--aies-brand);
  color: #fff;
  font-size: 10.5px;
  line-height: 17px;
  text-align: center;
}
.online-dot {
  position: absolute;
  left: 41px;
  top: 37px;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #c9c9c9;
  border: 2px solid var(--aies-surface);
}
.online-dot.on {
  background: #2f9e6e;
}
.panel {
  position: relative;
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.panel-head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px 20px;
  border-bottom: 1px solid var(--aies-border);
}
.panel-head b {
  font-size: 15px;
  color: var(--aies-ink);
}
.status {
  font-size: 11.5px;
  color: var(--aies-ink3);
}
.status.on {
  color: #2f9e6e;
}
.message-list {
  flex: 1;
  overflow-y: auto;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  background: var(--aies-paper);
}
.load-more {
  align-self: center;
  padding: 5px 14px;
  border: 1px solid var(--aies-border);
  border-radius: 14px;
  background: var(--aies-surface);
  color: var(--aies-ink2);
  font-size: 12px;
  cursor: pointer;
}
.message-row {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  max-width: 72%;
}
.message-row.mine {
  align-self: flex-end;
  align-items: flex-end;
}
.sender {
  font-size: 11px;
  color: var(--aies-ink3);
}
.bubble {
  padding: 8px 12px;
  border-radius: 10px;
  background: var(--aies-surface);
  border: 1px solid var(--aies-border);
  color: var(--aies-ink);
  font-size: 13.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}
.message-row.mine .bubble {
  background: var(--aies-brand);
  border-color: var(--aies-brand);
  color: #fff;
}
.message-row time {
  font-size: 10.5px;
  color: var(--aies-ink3);
}
.composer {
  border-top: 1px solid var(--aies-border);
  padding: 10px 16px;
  display: flex;
  gap: 12px;
  align-items: flex-end;
  background: var(--aies-surface);
}
.composer textarea {
  flex: 1;
  resize: none;
  border: 1px solid var(--aies-border);
  border-radius: 8px;
  padding: 8px 10px;
  font: inherit;
  font-size: 13.5px;
  color: var(--aies-ink);
  background: var(--aies-paper);
  outline: none;
}
.composer textarea:focus {
  border-color: var(--aies-brand);
}
.composer-side {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
}
.composer-side small {
  font-size: 10.5px;
  color: var(--aies-ink3);
}
.composer-side .send-error {
  color: #b91c1c;
}
.composer-side .retry-send {
  cursor: pointer;
  text-decoration: underline;
}
.to-bottom {
  position: absolute;
  right: 24px;
  bottom: 92px;
  padding: 6px 14px;
  border: 1px solid var(--aies-border);
  border-radius: 999px;
  background: var(--aies-surface);
  color: var(--aies-ink2);
  font-size: 12px;
  cursor: pointer;
  box-shadow: var(--aies-shadow);
}
.to-bottom:hover {
  border-color: var(--aies-brand);
  color: var(--aies-brand);
}
.composer-side button {
  padding: 7px 18px;
  border: none;
  border-radius: 8px;
  background: var(--aies-brand);
  color: #fff;
  font-size: 13px;
  cursor: pointer;
}
.composer-side button:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.empty {
  padding: 20px 16px;
  color: var(--aies-ink3);
  font-size: 12.5px;
  text-align: center;
}
.empty.big {
  margin: auto;
  font-size: 13.5px;
}

@media (max-width: 860px) {
  .contacts {
    width: 210px;
  }
  .online-dot {
    left: 38px;
  }
}
</style>
