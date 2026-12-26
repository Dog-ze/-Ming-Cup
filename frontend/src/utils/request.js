import { BASE_URL } from '@/config/env.js'
import { isAuthExpiredError, normalizeApiCode } from '@/utils/api-error.js'
import { authSessionVersion, authToken, clearAuthToken } from '@/utils/auth-session.js'
import { clearRecordSession } from '@/utils/record-session.js'
import { clearAiChatSession } from '@/utils/ai-chat-session.js'

const REQUEST_TIMEOUT_MS = 60_000
const TIMEOUT_CODES = new Set(['ETIMEDOUT', 'ERR_TIMED_OUT', 'TIMEOUT', 'TimeoutError'])

function isPlatformTimeout(error) {
  return error?.isTimeout === true || error?.timeout === true ||
    [error?.name, error?.code, error?.errCode].some(code => TIMEOUT_CODES.has(code)) ||
    [error?.errMsg, error?.message].some(message => /\b(?:timeout|timed out)\b|超時|超时/i.test(message || ''))
}

// 提示、缓存清理和取消请求都可能因运行平台而失败，不能阻止请求结束。
function bestEffort(action) {
  try {
    action()
  } catch {
    // 保留原始请求结果。
  }
}

/**
 * 平台回调只交付原始结果。响应解析放在 await 之后，避免回调抛错使 Promise 悬空。
 * 平台未触发 success / fail 时由本地计时器收尾，晚到的回调不再产生副作用。
 */
function send(options) {
  return new Promise(resolve => {
    let task
    let finished = false
    const finish = outcome => {
      if (finished) return
      finished = true
      clearTimeout(timer)
      resolve(outcome)
    }
    const timer = setTimeout(() => {
      finish({ failed: true, error: { isTimeout: true, errMsg: 'request:fail timeout' } })
      bestEffort(() => task?.abort?.())
    }, REQUEST_TIMEOUT_MS)

    try {
      task = uni.request({
        ...options,
        timeout: REQUEST_TIMEOUT_MS,
        success: response => finish({ response }),
        fail: error => finish({ failed: true, error })
      })
    } catch (error) {
      finish({ failed: true, error })
    }
  })
}

function invalidResponse(statusCode, empty = false) {
  return {
    code: 'INVALID_RESPONSE',
    isResponseError: true,
    statusCode,
    msg: empty ? '服务器返回空响应，请稍后重试' : '服务器响应格式异常，请稍后重试'
  }
}

function apiError(code, statusCode, result) {
  const message = typeof result?.msg === 'string' ? result.msg.trim() : ''
  return { code, isApiError: true, statusCode, msg: message || '请求失败', data: result?.data }
}

// 返回 { data } 或 { error }。先检查 HTTP，再解释后端 Result。
function decode(response) {
  if (!response || typeof response !== 'object' || Array.isArray(response)) {
    return { error: invalidResponse(undefined, response == null) }
  }
  // 部分旧适配器只提供 data。显式给出的非法状态码不能当成 200。
  const status = Object.prototype.hasOwnProperty.call(response, 'statusCode')
    ? normalizeApiCode(response.statusCode)
    : 200
  if (status === null || status < 100 || status > 599) {
    return { error: invalidResponse(response.statusCode) }
  }
  if (status >= 500) {
    return { error: {
      code: 'SERVER_ERROR', isServerError: true, statusCode: status,
      msg: '服务器暂时不可用，请稍后重试'
    } }
  }
  if (status === 204) return { error: invalidResponse(status, true) }

  const result = response.data
  const isObject = result !== null && typeof result === 'object' && !Array.isArray(result)
  const code = isObject && Object.prototype.hasOwnProperty.call(result, 'code')
    ? normalizeApiCode(result.code)
    : null

  // HTTP 401 本身足以判定未授权，即使没有响应体，也不能按普通空数据处理。
  if (status === 401) {
    return { error: apiError(isAuthExpiredError({ code }) ? code : 401, status, result) }
  }
  if (status < 200 || status >= 300) {
    if (status >= 400 && code !== null && code !== 0) {
      return { error: apiError(code, status, result) }
    }
    return { error: {
      code: 'HTTP_ERROR', isHttpError: true, statusCode: status,
      msg: `请求失败（HTTP ${status}），请稍后重试`
    } }
  }
  if (result == null || (typeof result === 'string' && !result.trim())) {
    return { error: invalidResponse(status, true) }
  }
  if (code === null) return { error: invalidResponse(status) }
  if (code !== 0) return { error: apiError(code, status, result) }
  // data 可以为 null、false、0 或空字符串，不能用真假值判断成功。
  if (!Object.prototype.hasOwnProperty.call(result, 'data') || result.data === undefined) {
    return { error: invalidResponse(status) }
  }
  return { data: result.data }
}

function reportError(error, token) {
  let title = error.msg
  if (isAuthExpiredError(error)) {
    if (token) {
      bestEffort(() => clearAuthToken())
      bestEffort(() => {
        try {
          uni.removeStorageSync('user')
        } catch {
          uni.setStorageSync('user', '')
        }
      })
      bestEffort(() => clearRecordSession())
      bestEffort(() => clearAiChatSession())
    }
    title = error.code === 40103
      ? '账号已停用，请联系管理员'
      : (token ? '登录已失效，请重新登录' : '请先登录')
  }
  bestEffort(() => uni.showToast({ title, icon: 'none' }))
}

/** 统一 JSON 请求。游客不携带 JWT，切换账号后的旧请求只静默拒绝。 */
export async function request({ url, method = 'GET', data, responseType, silent = false }) {
  const token = authToken.value
  const sessionVersion = authSessionVersion.value
  const outcome = await send({
    url: `${BASE_URL}${url}`,
    method,
    data,
    responseType,
    header: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    }
  })

  // 成功、业务错误、HTTP 错误和断网均先校验会话。游客登录和同 Token 重登也会改变版本。
  if (token !== authToken.value || sessionVersion !== authSessionVersion.value) {
    throw { code: 'STALE_SESSION', isStaleSessionError: true }
  }

  // 某些运行端通过 fail 交付带状态码的 HTTP 错误，不能把明确的 401 当作断网。
  const failStatus = outcome.failed ? normalizeApiCode(outcome.error?.statusCode) : null
  if (outcome.failed && !(failStatus >= 400 && failStatus <= 599)) {
    const timedOut = isPlatformTimeout(outcome.error)
    const error = {
      code: 'NETWORK_ERROR', isNetworkError: true, isTimeout: timedOut, error: outcome.error,
      msg: timedOut ? '请求超时，请重试' : '网络连接失败，请检查网络或后端服务'
    }
    if (!silent) reportError(error, token)
    throw error
  }

  const result = decode(outcome.failed ? outcome.error : outcome.response)
  if (result.error) {
    if (!silent || isAuthExpiredError(result.error)) reportError(result.error, token)
    throw result.error
  }
  return result.data
}
