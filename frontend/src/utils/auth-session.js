import { ref } from 'vue'
import { createOperationId } from './operation-id.mjs'
import { clearBrewRecordDraft } from './brew-record-draft.mjs'

export const AUTH_DRAFT_SESSION_KEY = 'record_draft_session_v1'

/**
 * 登录态的唯一真源。
 *
 * 背景（真实故障）：store 里的 isLoggedIn 原来是
 *   `getters: { isLoggedIn: () => Boolean(uni.getStorageSync('token')) }`
 * Pinia 会用 computed 包装 getter，而 `uni.getStorageSync` 是非响应式的，
 * 于是这个 getter 的依赖集合为空：**首次求值后就被缓存**，之后再写 token
 * 也不会让它失效。表现就是「点登录 → 提示登录成功 → 个人页仍是未登录卡片」，
 * 只能重启 App 才恢复。
 *
 * 所以 token 必须放在响应式状态里：内存里的 ref 负责触发更新，
 * 本地存储负责冷启动恢复。
 */
export const authToken = ref(readStoredToken())
// 每次登录或退出递增，用于识别请求发出后已经被替换的旧会话。
export const authSessionVersion = ref(0)
let draftSession = authToken.value ? readDraftSession() : ''

function readDraftSession() {
  try {
    const value = uni.getStorageSync(AUTH_DRAFT_SESSION_KEY)
    return typeof value === 'string' ? value : ''
  } catch {
    return ''
  }
}

export function currentDraftSession() {
  return authToken.value && draftSession && matchesStoredSession() &&
    draftSession === readDraftSession() ? draftSession : ''
}

function clearDraftSession() {
  draftSession = ''
  let cleared = true
  try {
    uni.removeStorageSync(AUTH_DRAFT_SESSION_KEY)
  } catch {
    try { uni.setStorageSync(AUTH_DRAFT_SESSION_KEY, '') } catch { cleared = false }
  }
  clearBrewRecordDraft()
  return cleared
}

// 跨标签页操作前校验会话是否已被替换，不改变本页的响应式登录状态。
export function matchesStoredSession() {
  return readStoredToken() === authToken.value
}

function readStoredToken() {
  try {
    return String(uni.getStorageSync('token') || '')
  } catch {
    return ''
  }
}

/** 是否已登录。读的是响应式 ref，token 一变所有页面立即同步。 */
export function hasAuthToken() {
  return Boolean(authToken.value)
}

/**
 * 写入登录态。登录成功后必须调用本方法，而不是直接 uni.setStorageSync。
 */
export function setAuthToken(token) {
  const canPersist = clearDraftSession()
  authToken.value = String(token || '')
  try {
    // 避免把新凭证与未能擦除的旧草稿会话标记一起留在磁盘。
    if (!canPersist) uni.removeStorageSync('token')
    else uni.setStorageSync('token', authToken.value)
    if (canPersist && authToken.value) {
      const id = createOperationId('draft')
      uni.setStorageSync(AUTH_DRAFT_SESSION_KEY, id)
      draftSession = id
    }
  } catch {
    // 存储失败不影响本次运行期内的登录态（内存里仍然是已登录）。
  }
  authSessionVersion.value += 1
}

/**
 * 清除登录态（退出登录 / 登录失效）。
 */
export function clearAuthToken() {
  clearDraftSession()
  authToken.value = ''
  try {
    try {
      uni.removeStorageSync('token')
    } catch {
      uni.setStorageSync('token', '')
    }
  } catch {
    // 存储不可用时，内存登录态仍保持清空。
  }
  authSessionVersion.value += 1
}
