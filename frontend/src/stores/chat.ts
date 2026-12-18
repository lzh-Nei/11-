import { defineStore } from 'pinia'

/**
 * 聊天未读（全局）：侧栏角标与聊天页共用。
 * 会话以 `peer:{userId}` / `group:{classId}` 作为唯一键，切换会话时同步当前会话避免重复计数。
 */
export const useChatStore = defineStore('chat', {
  state: () => ({
    unreadByPeer: {} as Record<number, number>,
    unreadByClass: {} as Record<number, number>,
    /** 当前打开的会话键（'' 表示未打开任何会话） */
    activeKey: ''
  }),
  getters: {
    totalUnread: (state) =>
      Object.values(state.unreadByPeer).reduce((sum, count) => sum + (Number(count) || 0), 0) +
      Object.values(state.unreadByClass).reduce((sum, count) => sum + (Number(count) || 0), 0)
  },
  actions: {
    /** 以服务端会话列表为准整体对齐一对一未读数 */
    syncContacts(list: { userId: number; unread: number }[]) {
      const next: Record<number, number> = {}
      list.forEach((item) => {
        if (item.unread > 0) next[item.userId] = item.unread
      })
      this.unreadByPeer = next
    },
    /** 以服务端班级群列表为准整体对齐群未读数 */
    syncGroups(list: { classId: number; unread: number }[]) {
      const next: Record<number, number> = {}
      list.forEach((item) => {
        if (item.unread > 0) next[item.classId] = item.unread
      })
      this.unreadByClass = next
    },
    addUnread(peerId: number) {
      this.unreadByPeer[peerId] = (this.unreadByPeer[peerId] ?? 0) + 1
    },
    addGroupUnread(classId: number) {
      this.unreadByClass[classId] = (this.unreadByClass[classId] ?? 0) + 1
    },
    clearPeer(peerId: number) {
      delete this.unreadByPeer[peerId]
    },
    clearGroup(classId: number) {
      delete this.unreadByClass[classId]
    },
    /** 当前正在查看的会话（全局提醒据此跳过已读会话） */
    setActive(key: string) {
      this.activeKey = key
    },
    reset() {
      this.unreadByPeer = {}
      this.unreadByClass = {}
      this.activeKey = ''
    }
  }
})
