import { BASE_URL } from '@/config/env.js'
import { authToken, authSessionVersion, clearAuthToken } from '@/utils/auth-session.js'
import { clearRecordSession } from '@/utils/record-session.js'
import { clearAiChatSession } from '@/utils/ai-chat-session.js'
import { createSseParser } from '@/utils/sse.mjs'
import { isAuthExpiredError, normalizeApiCode } from '@/utils/api-error.js'

// 页面只展示白名单文案，不直接渲染网关或上游异常正文。
const messages = {
  INSUFFICIENT_POINTS: '积分不足，请前往积分中心领取积分。',
  RATE_LIMITED: '提问过于频繁，请稍后再试。',
  DUPLICATE_REQUEST: '当前问题已受理，请勿重复提交。',
  CONNECT_TIMEOUT: 'AI 服务连接超时，请稍后重试。',
  READ_TIMEOUT: 'AI 回答等待超时，请重新提问。',
  STREAM_INTERRUPTED: '回答意外中断，请重新提问。',
  WAIT_CANCELLED: '已停止等待，问题已放回输入框。再次发送前请先核对积分。',
  SSE_PARSE_ERROR: 'AI 回答数据格式异常，请重新提问。',
  CALLBACK_ERROR: 'AI 回答展示失败，请重新提问。',
  INVALID_CLASSIFICATION: 'AI 暂时没能完成问题分类，请稍后重试。',
  REFUND_FAILED: '积分退还异常，请联系管理员。',
  REFUND_PENDING: '本次回答未能完成，积分退款正在自动处理中，请稍后核对。',
  RECOMMENDATION_EXPIRED: '推荐会话已失效，聊天记录已保留，请重新说明推荐条件。',
  RECOMMENDATION_LIMIT: '推荐条件过多，聊天记录已保留，请重新说明推荐条件。',
  INVALID_LOCATION: '位置信息不完整，请重新选择所在城市。',
  AI_BUSY: '当前 AI 服务繁忙，请稍后再试。',
  SERVICE_UNAVAILABLE: 'AI 服务暂时不可用，请稍后重试。',
  NETWORK_ERROR: '网络连接失败，请检查网络。',
  LOGIN_EXPIRED: '登录已失效，请重新登录。',
  ACCOUNT_DISABLED: '账号已停用，请联系管理员',
  INVALID_REQUEST: '请求信息不完整，请检查后重试。'
}

export function chatError(code) {
  const safe = typeof code === 'string' && Object.prototype.hasOwnProperty.call(messages, code)
    ? code : 'SERVICE_UNAVAILABLE'
  return { code: safe, message: messages[safe] }
}

function parseJson(data) {
  if (typeof data !== 'string') return data
  try { return JSON.parse(data) } catch { return null }
}


/** 失败提示和缓存清理不能让请求结束逻辑再次抛出异常。 */
function bestEffort(action) {
  try { action() } catch {}
}

function isObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}

// 先识别账号停用，再判断普通认证失效。JSON 业务码和 SSE 错误共用。
function authErrorCode(rawCode, status) {
  const code = normalizeApiCode(rawCode)
  if (code === 40103 || rawCode === 'ACCOUNT_DISABLED') return 'ACCOUNT_DISABLED'
  if (status === 401 || isAuthExpiredError({ code }) || rawCode === 'LOGIN_EXPIRED') {
    return 'LOGIN_EXPIRED'
  }
  return null
}

// 后端默认总时限为 50 秒，另留时间给网络传输和收尾。
const STREAM_TIMEOUT_MS = 65_000
const RECEIPT_STORAGE_PREFIX = 'ai_chat_receipt:'
const RECEIPT_MAX_AGE_MS = 24 * 60 * 60 * 1000
const RECEIPT_RETRY_DELAYS = [2_000, 5_000, 15_000, 30_000, 60_000]
let receiptSession
let watchingReceiptNetwork = false

function isReceiptRequestId(id) {
  return typeof id === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(id)
}

function clearReceipt(session, id) {
  session.pending.delete(id)
  if (session.storagePrefix) bestEffort(() => uni.removeStorageSync(session.storagePrefix + id))
}

function currentReceiptSession() {
  const token = authToken.value
  const version = authSessionVersion.value
  if (receiptSession?.token === token && receiptSession.version === version) return receiptSession

  clearTimeout(receiptSession?.timer)
  const pending = new Map()
  // JWT 的公开载荷只用于隔离本地待办。实际回执仍用完整凭证，由服务端验证归属。
  const tokenPayload = token.split('.')[1]
  const storagePrefix = tokenPayload ? `${RECEIPT_STORAGE_PREFIX}${tokenPayload}:` : ''
  if (storagePrefix) bestEffort(() => {
    const now = Date.now()
    for (const key of uni.getStorageInfoSync().keys) {
      if (!key.startsWith(RECEIPT_STORAGE_PREFIX)) continue
      const expiresAt = uni.getStorageSync(key)
      if (!Number.isFinite(expiresAt) || expiresAt <= now) {
        uni.removeStorageSync(key)
      } else if (key.startsWith(storagePrefix)) {
        const id = key.slice(storagePrefix.length)
        if (isReceiptRequestId(id)) pending.set(id, { expiresAt })
      }
    }
  })
  receiptSession = { token, version, storagePrefix, pending, running: false, retry: 0, timer: null }
  return receiptSession
}

/** 恢复前台或重新联网时立即补发，只调用幂等回执接口。 */
export async function resumeAiChatReceipts() {
  if (!watchingReceiptNetwork && typeof uni.onNetworkStatusChange === 'function') {
    bestEffort(() => {
      uni.onNetworkStatusChange(({ isConnected }) => {
        if (isConnected) void resumeAiChatReceipts()
      })
      watchingReceiptNetwork = true
    })
  }

  const session = currentReceiptSession()
  if (!session.token || session.running || !session.pending.size) return
  clearTimeout(session.timer)
  session.running = true
  try {
    for (const [id, receipt] of session.pending) {
      if (receipt.expiresAt <= Date.now()) {
        clearReceipt(session, id)
        continue
      }
      const acknowledged = await acknowledgeAiChat(id, session.token)
      if (currentReceiptSession() !== session) return
      if (acknowledged) {
        clearReceipt(session, id)
      } else {
        bestEffort(() => receipt.onPending?.())
        delete receipt.onPending
      }
    }
  } finally {
    session.running = false
    if (receiptSession === session && session.pending.size) {
      const lastDelay = RECEIPT_RETRY_DELAYS.length - 1
      session.timer = setTimeout(() => void resumeAiChatReceipts(), RECEIPT_RETRY_DELAYS[session.retry])
      session.retry = Math.min(session.retry + 1, lastDelay)
    } else {
      session.retry = 0
    }
  }
}

function queueAiChatReceipt(requestId, onPending) {
  const session = currentReceiptSession()
  if (!session.token || !isReceiptRequestId(requestId) || session.pending.has(requestId)) return
  const expiresAt = Date.now() + RECEIPT_MAX_AGE_MS
  session.pending.set(requestId, { expiresAt, onPending })
  // 每条回执单独保存，避免不同标签页提交不同问题时覆盖彼此的待办。
  if (session.storagePrefix) bestEffort(() => uni.setStorageSync(session.storagePrefix + requestId, expiresAt))
  void resumeAiChatReceipts()
}

/**
 * H5 实时读取字节流，其它端保持 uni.request 完整响应解析。
 * 由统一的 handlers 管理终止状态，所有后续事件与重复回调均失效。
 */
export function streamAiChat(data, callbacks) {
  const version = authSessionVersion.value
  const token = authToken.value
  const sameSession = () => version === authSessionVersion.value && token === authToken.value
  let ended = false
  let received = false
  const handlers = {
    isActive() {
      if (!sameSession()) ended = true
      return !ended
    },
    onEvent(event) {
      if (!handlers.isActive()) return false
      if (event.event === 'error') {
        handlers.onError(event.data?.code)
        return false
      }
      if (event.event === 'delta') {
        if (!isObject(event.data) || typeof event.data.content !== 'string') {
          handlers.onError('SSE_PARSE_ERROR')
          return false
        }
        if (event.data.content) received = true
      } else if (event.event === 'done') {
        if (!isObject(event.data)) {
          handlers.onError('SSE_PARSE_ERROR')
          return false
        }
        if (!received) {
          handlers.onError('SERVICE_UNAVAILABLE')
          return false
        }
      } else {
        // 未知事件不参与问茶状态变化。
        return true
      }

      let displayed
      try {
        displayed = callbacks.onEvent?.(event)
      } catch {
        handlers.onError('CALLBACK_ERROR')
        return false
      }
      // done 需要页面回调先成功执行，否则必须可以进入错误收尾。
      if (event.event === 'done') {
        const shouldAcknowledge = handlers.isActive() && callbacks.onEvent && displayed !== false
        ended = true
        if (shouldAcknowledge) queueAiChatReceipt(data?.requestId, callbacks.onSettlementUnconfirmed)
      }
      return handlers.isActive()
    },
    onError(code) {
      if (!handlers.isActive()) return
      ended = true
      const authCode = authErrorCode(code)
      if (authCode) code = authCode
      let authInvalidated = false
      if (authCode && token && sameSession()) {
        // 清登录态会同步触发页面的会话监听，先置终态，防止重复回调。
        bestEffort(() => clearAuthToken())
        // 仅在本次失效确实切换到游客会话时清缓存，避免误清新登录账号。
        const isInvalidatedSession = () =>
          authSessionVersion.value === version + 1 && !authToken.value
        if (!isInvalidatedSession()) return
        bestEffort(() => {
          try {
            uni.removeStorageSync('user')
          } catch {
            uni.setStorageSync('user', '')
          }
        })
        if (!isInvalidatedSession()) return
        bestEffort(() => clearRecordSession())
        if (!isInvalidatedSession()) return
        bestEffort(() => clearAiChatSession())
        if (!isInvalidatedSession()) return
        authInvalidated = true
      }
      if (received && code === 'NETWORK_ERROR') code = 'STREAM_INTERRUPTED'
      bestEffort(() => callbacks.onError?.({ ...chatError(code), authInvalidated }))
    },
    onFinished() {
      if (handlers.isActive()) handlers.onError('STREAM_INTERRUPTED')
    }
  }

  let task
  try {
  // #ifdef H5
    task = streamInBrowser(data, handlers)
  // #endif

  // #ifndef H5
    task = streamInNativeApp(data, handlers)
  // #endif
  } catch {
    handlers.onError('NETWORK_ERROR')
  }

  return { abort(byUser = false) {
    if (handlers.isActive()) handlers.onError(byUser ? 'WAIT_CANCELLED' : 'STREAM_INTERRUPTED')
    bestEffort(() => task?.abort())
  } }
}

/** 展示 done 后提交结算回执。无需展示的业务异常，不自动清登录态或改写已回答状态。 */
function acknowledgeAiChat(requestId, token) {
  return new Promise(resolve => {
    try {
      uni.request({
        url: `${BASE_URL}/api/ai/chat/${encodeURIComponent(requestId)}/ack`,
        method: 'POST',
        timeout: 10_000,
        header: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`
        },
        success(response) {
          resolve(response?.statusCode === 200 && normalizeApiCode(response?.data?.code) === 0 &&
            response?.data?.data === true)
        },
        fail() { resolve(false) }
      })
    } catch {
      resolve(false)
    }
  })
}

function streamInBrowser(data, handlers) {
  const controller = new AbortController()
  const timer = setTimeout(() => {
    handlers.onError('READ_TIMEOUT')
    bestEffort(() => controller.abort())
  }, STREAM_TIMEOUT_MS)

  void (async () => {
    let reader
    let reachedEOF = false
    try {
      const response = await fetch(`${BASE_URL}/api/ai/chat/stream`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'text/event-stream, application/json',
          ...(authToken.value ? { Authorization: `Bearer ${authToken.value}` } : {})
        },
        body: JSON.stringify(data),
        signal: controller.signal
      })
      if (!handlers.isActive()) return
      if (!response.ok || response.headers.get('content-type')?.includes('json')) {
        handleHttpError(response.status, parseJson(await response.text()), handlers)
        return
      }
      if (!response.body) {
        handlers.onError('SERVICE_UNAVAILABLE')
        return
      }

      const parser = createSseParser(event => handlers.onEvent(event))
      reader = response.body.getReader()
      const decoder = new TextDecoder('utf-8', { fatal: true })
      while (handlers.isActive()) {
        const { done, value } = await reader.read()
        if (!handlers.isActive()) return
        if (done) {
          reachedEOF = true
          break
        }
        try {
          parser.push(decoder.decode(value, { stream: true }))
        } catch {
          handlers.onError('SSE_PARSE_ERROR')
          return
        }
      }

      if (handlers.isActive()) {
        try {
          parser.push(decoder.decode())
          parser.finish()
        } catch {
          handlers.onError('SSE_PARSE_ERROR')
        }
        handlers.onFinished()
      }
    } catch {
      // reader.read / fetch 抛错均走网络错误；主动结束的请求不会重复提示。
      handlers.onError('NETWORK_ERROR')
    } finally {
      clearTimeout(timer)
      if (reader) {
        // done/error 已到达时无需等待服务端关闭 TCP 连接。
        if (!reachedEOF) bestEffort(() => { void reader.cancel().catch(() => {}) })
        bestEffort(() => reader.releaseLock())
      } else if (!reachedEOF) {
        bestEffort(() => controller.abort())
      }
    }
  })()

  return { abort() {
    clearTimeout(timer)
    controller.abort()
  } }
}

function streamInNativeApp(data, handlers) {
  const parser = createSseParser(event => handlers.onEvent(event))
  const task = uni.request({
    url: `${BASE_URL}/api/ai/chat/stream`,
    method: 'POST',
    timeout: STREAM_TIMEOUT_MS,
    data,
    dataType: 'text',
    header: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream, application/json',
      ...(authToken.value ? { Authorization: `Bearer ${authToken.value}` } : {})
    },
    success(response) {
      if (!handlers.isActive()) return
      if (!response || typeof response !== 'object' || !Number.isInteger(response.statusCode)) {
        handlers.onError('SSE_PARSE_ERROR')
        return
      }
      const body = parseJson(response.data)
      if (response.statusCode < 200 || response.statusCode >= 300 || body?.code != null) {
        handleHttpError(response.statusCode, body, handlers)
        return
      }
      if (typeof response.data !== 'string') {
        handlers.onError('SSE_PARSE_ERROR')
        return
      }
      try {
        parser.push(response.data)
        parser.finish()
      } catch {
        handlers.onError('SSE_PARSE_ERROR')
      }
      handlers.onFinished()
    },
    fail(error) {
      const status = normalizeApiCode(error?.statusCode)
      if (status !== null && status >= 400 && status <= 599) {
        handleHttpError(status, parseJson(error.data), handlers)
        return
      }
      const timedOut = /timeout|timed out/i.test(error?.errMsg || '')
      handlers.onError(timedOut ? 'READ_TIMEOUT' : 'NETWORK_ERROR')
    }
  })
  return { abort: () => task?.abort() }
}

function handleHttpError(status, body, handlers) {
  const authCode = authErrorCode(body?.code, status)
  if (authCode) return handlers.onError(authCode)
  const code = normalizeApiCode(body?.code)
  if (code === 40902) return handlers.onError('INSUFFICIENT_POINTS')
  if (code === 40903) return handlers.onError('DUPLICATE_REQUEST')
  if (code === 50302) return handlers.onError('REFUND_FAILED')
  if (code === 50303) return handlers.onError('REFUND_PENDING')
  if (code === 40001) return handlers.onError('INVALID_LOCATION')
  if (status === 429 || code === 42901) return handlers.onError('RATE_LIMITED')
  if (status === 400 || code === 400) return handlers.onError('INVALID_REQUEST')
  handlers.onError('SERVICE_UNAVAILABLE')
}
