import { defineStore } from 'pinia'
import { adminSessionStorage, pickAdminProfile, sameAdminSession } from './admin-session-storage.js'

export { sameAdminSession }
export const adminViewSessionKey = Symbol('adminViewSession')

export function isAdminProfile(profile) {
  return profile && Number.isSafeInteger(profile.id) && profile.id > 0
    && typeof profile.username === 'string' && profile.username.length > 0
    && typeof profile.expiresAt === 'string' && Number.isFinite(expiresAtMillis(profile.expiresAt))
}

function expiresAtMillis(value) {
  // The backend's offset-free LocalDateTime uses Asia/Shanghai.
  return Date.parse(/(?:Z|[+-]\d{2}:?\d{2})$/i.test(value) ? value : value + '+08:00')
}

export const useAdminStore = defineStore('admin', {
  state: () => ({ token: '', profile: null, sessionVersion: 0 }),
  getters: {
    hasSession: (state) => Boolean(state.token && isAdminProfile(state.profile)),
    isExpired: (state) => !isAdminProfile(state.profile)
      || expiresAtMillis(state.profile.expiresAt) <= Date.now(),
  },
  actions: {
    sessionSnapshot() {
      return { token: this.token, sessionVersion: this.sessionVersion }
    },
    async restore() {
      const { session } = await adminSessionStorage.transact()
      this.$patch(session)
      return { token: session.token, sessionVersion: session.sessionVersion }
    },
    captureSession() {
      return this.restore()
    },
    async isCurrentSession(expected) {
      return sameAdminSession(expected, await this.restore())
    },
    async setSession(token, profile, expected) {
      if (typeof token !== 'string' || !token || !isAdminProfile(profile)) {
        throw new Error('服务器未返回有效的管理员会话，请重试')
      }
      return this.commitSession(expected, (previous) => ({
        token, profile: pickAdminProfile(profile), sessionVersion: previous.sessionVersion + 1,
      }))
    },
    async clearSession(expected) {
      return this.commitSession(expected, (previous) => (
        previous.token || previous.profile
          ? { token: '', profile: null, sessionVersion: previous.sessionVersion + 1 }
          : previous
      ))
    },
    async updateProfile(profile, expected) {
      if (!isAdminProfile(profile)) throw new Error('服务器未返回有效的管理员资料，请重试')
      return this.commitSession(expected, (previous) => {
        if (!previous.token || previous.profile?.id !== profile.id) {
          throw new Error('服务器返回的管理员资料与当前会话不符')
        }
        const nextProfile = pickAdminProfile(profile)
        return Object.keys(nextProfile).every((field) => nextProfile[field] === previous.profile[field])
          ? previous
          : { ...previous, profile: nextProfile }
      })
    },
    async commitSession(expected, change) {
      const { session, applied } = await adminSessionStorage.transact((previous) => (
        sameAdminSession(previous, expected) ? change(previous) : undefined
      ))
      this.$patch(session)
      return applied
    },
  },
})
