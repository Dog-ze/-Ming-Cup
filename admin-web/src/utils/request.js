import axios from 'axios'
import { ElMessage } from 'element-plus'
import { pinia } from '../stores/index.js'
import { sameAdminSession, useAdminStore } from '../stores/admin.js'

export const adminSessionExpiredEvent = 'admin-session-expired'

const request = axios.create({
  baseURL: import.meta.env?.VITE_API_BASE_URL || '/api',
  timeout: 10000,
})

export const isCanceledAdminRequest = (error) => axios.isCancel(error)

export function isAdminSessionInvalid(error) {
  const status = error?.response?.status
  return !(status >= 500) && ([40101, 40103].includes(error?.businessCode) || status === 401)
}

export async function expireAdminSession(store, session, error) {
  if (!await store.clearSession(session)) return false
  if (error.businessCode === 40103) ElMessage.warning(error.message || '管理员账号已停用')
  return true
}

async function checkSession(config) {
  const store = useAdminStore(pinia)
  const current = await store.captureSession()
  if (config.adminSession !== undefined && !sameAdminSession(config.adminSession, current)) {
    throw new axios.CanceledError('管理员会话已变化', config)
  }
  return current
}

async function handleFailure(config, error) {
  if (!config?.adminSession) throw error
  await checkSession(config)
  if (config.adminSession.token && !config.adminAuthMode && isAdminSessionInvalid(error)) {
    const store = useAdminStore(pinia)
    if (await expireAdminSession(store, config.adminSession, error)) {
      window.dispatchEvent(new Event(adminSessionExpiredEvent))
    }
    throw new axios.CanceledError('管理员会话已失效', config)
  }
  throw error
}

request.interceptors.request.use(async (config) => {
  // Preserve the identity observed before awaiting storage, even if a response or a
  // storage notification changes the Pinia state while the transaction is queued.
  const store = useAdminStore(pinia)
  config.adminSession = config.adminSession === undefined ? store.sessionSnapshot() : config.adminSession
  const session = await checkSession(config)

  config.headers.delete('Authorization')
  if (config.adminAuthMode !== 'login' && session.token) {
    config.headers.set('Authorization', `Bearer ${session.token}`)
  }

  return config
})

request.interceptors.response.use(
  async (response) => {
    const { config, data: body } = response
    await checkSession(config)
    if (body?.code === 0) return body.data

    const error = new Error(body?.msg || '服务器未返回有效数据，请稍后重试')
    error.businessCode = Number(body?.code)
    return handleFailure(config, error)
  },
  (error) => {
    if (isCanceledAdminRequest(error) || !error.config) throw error
    const { config, response } = error
    const body = response?.data
    error.businessCode = Number(body?.code)
    if (response?.status >= 500) {
      error.message = '服务器暂时无法处理请求，请稍后重试'
    } else if (body?.msg) {
      error.message = body.msg
    } else if (!response) {
      error.message = '网络连接异常或请求超时，请重试'
    }
    return handleFailure(config, error)
  },
)

export default request
