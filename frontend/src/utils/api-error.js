// 401：未授权；40101：登录失效；40103：账号被停用。
export const AUTH_ERROR_CODES = [401, 40101, 40103]

/**
 * 后端 Result.code 是 Java int。兼容数字和规范的十进制整数字符串。
 * 先验证类型和格式，避免 Number(null)、Number(false) 等变成成功码 0。
 */
export function normalizeApiCode(value) {
  if (typeof value === 'string' && /^(0|[1-9]\d*)$/.test(value)) {
    value = Number(value)
  }
  return Number.isInteger(value) && value >= 0 && value <= 2147483647 ? value : null
}

export function isAuthExpiredError(error) {
  if (!error || typeof error !== 'object' || error.isStaleSessionError) return false
  return AUTH_ERROR_CODES.includes(normalizeApiCode(error.code))
}
