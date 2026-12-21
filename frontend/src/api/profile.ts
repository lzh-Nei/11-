import request from './request'
import type { MeInfo } from './auth'

/* 个人资料自助更新（ProfileController 真身；仅姓名/手机号可改） */

export interface UpdateProfilePayload {
  realName: string
  phone: string
}

export const profileApi = {
  /** PUT /api/profile：更新姓名/手机号，返回最新 UserVO */
  async update(payload: UpdateProfilePayload): Promise<MeInfo> {
    if (!globalThis.crypto?.subtle) {
      return (await request.put('/profile', payload)) as unknown as MeInfo
    }
    const { id, key } = (await request.post('/profile/key')) as unknown as { id: string; key: string }
    const raw = Uint8Array.from(atob(key), char => char.charCodeAt(0))
    const secret = await crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt'])
    const iv = crypto.getRandomValues(new Uint8Array(12))
    const encoder = new TextEncoder()
    const additionalData = encoder.encode('profile:v1:' + id)
    const encrypted = await crypto.subtle.encrypt(
      { name: 'AES-GCM', iv, additionalData }, secret, encoder.encode(JSON.stringify(payload))
    )
    const packed = new Uint8Array(iv.length + encrypted.byteLength)
    packed.set(iv)
    packed.set(new Uint8Array(encrypted), iv.length)
    const data = btoa(String.fromCharCode(...packed))
    return (await request.put('/profile/secure', { id, data })) as unknown as MeInfo
  }
}
