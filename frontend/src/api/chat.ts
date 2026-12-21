import request from './request'

/** 会话列表项（V20 chat:use） */
export interface ChatContact {
  userId: number
  realName: string
  role: string
  online: boolean
  lastContent: string | null
  lastTime: string | null
  unread: number
}

/** 聊天消息 */
export interface ChatMessage {
  id: number
  senderId: number
  receiverId: number
  content: string
  read: boolean
  createTime: string
}

/** 班级群会话项（V22 chat:use） */
export interface ChatGroup {
  classId: number
  className: string
  teacherName: string | null
  memberCount: number
  lastContent: string | null
  lastSenderName: string | null
  lastTime: string | null
  unread: number
}

/** 班级群消息 */
export interface ChatGroupMessage {
  id: number
  classId: number
  senderId: number
  senderName: string
  content: string
  createTime: string
}

export const chatApi = {
  async contacts(): Promise<ChatContact[]> {
    return (await request.get('/chat/contacts')) as unknown as ChatContact[]
  },
  /** 历史消息：beforeId 用于加载更早一页，返回时间正序 */
  async messages(peerId: number, beforeId?: number, size = 30): Promise<ChatMessage[]> {
    const params: Record<string, unknown> = { peerId, size }
    if (beforeId) params.beforeId = beforeId
    return (await request.get('/chat/messages', { params })) as unknown as ChatMessage[]
  },
  async send(receiverId: number, content: string): Promise<ChatMessage> {
    return (await request.post('/chat/messages', { receiverId, content })) as unknown as ChatMessage
  },
  async markRead(peerId: number, through?: number): Promise<{ updated: number }> {
    return (await request.post(`/chat/conversations/${peerId}/read`, null, { params: { through } })) as unknown as {
      updated: number
    }
  },
  /** 我参与的班级群会话列表 */
  async groups(): Promise<ChatGroup[]> {
    return (await request.get('/chat/groups')) as unknown as ChatGroup[]
  },
  /** 班级群历史：beforeId 用于加载更早一页，返回时间正序 */
  async groupMembers(classId: number): Promise<number[]> {
    return (await request.get(`/chat/groups/${classId}/members`)) as unknown as number[]
  },
  async groupMessages(classId: number, beforeId?: number, size = 30): Promise<ChatGroupMessage[]> {
    const params: Record<string, unknown> = { size }
    if (beforeId) params.beforeId = beforeId
    return (await request.get(`/chat/groups/${classId}/messages`, { params })) as unknown as ChatGroupMessage[]
  },
  async sendGroup(classId: number, content: string): Promise<ChatGroupMessage> {
    return (await request.post(`/chat/groups/${classId}/messages`, { content })) as unknown as ChatGroupMessage
  },
  async markGroupRead(classId: number, through?: number): Promise<{ updated: number }> {
    return (await request.post(`/chat/groups/${classId}/read`, null, { params: { through } })) as unknown as {
      updated: number
    }
  }
}
