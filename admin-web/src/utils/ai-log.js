export const scopes = {
  IN_SCOPE: '服务范围内',
  OUT_OF_SCOPE: '超出服务范围',
  UNCLEAR: '问题不明确',
}

export const intents = {
  BREW_GUIDE: '冲泡方法',
  TEA_INFO: '茶叶知识',
  TEAWARE: '茶具使用',
  RECOMMEND: '茶叶推荐',
  GENERAL: '其他茶相关问题',
}

export const statuses = {
  PROCESSING: '处理中',
  SUCCESS: '成功',
  OUT_OF_SCOPE: '超出范围',
  CLARIFICATION: '需要补充信息',
  TEA_NOT_FOUND: '茶库未命中',
  FAILED: '问答失败',
  REFUND_FAILED: '积分退还异常',
}

export const stages = {
  VALIDATE: '参数校验', RATE_LIMIT: '请求限流', POINTS: '积分处理',
  CLASSIFY: 'AI 问题分类', CONTEXT: '准备问答资料', ANSWER: 'AI 生成回答',
  DELIVERY: '发送回答', REFUND: '退还积分',
}

const colors = {
  IN_SCOPE: 'success', UNCLEAR: 'warning', PROCESSING: 'primary', SUCCESS: 'success',
  CLARIFICATION: 'warning', TEA_NOT_FOUND: 'warning', FAILED: 'danger', REFUND_FAILED: 'danger',
}

const reasons = {
  OUTPUT_TOKEN_LIMIT: '达到输出 Token 上限，回答被截断',
  CONNECT_TIMEOUT: 'AI 连接超时', READ_TIMEOUT: 'AI 响应超时', DNS_ERROR: '域名解析异常',
  TLS_ERROR: '安全连接异常', CONNECT_ERROR: 'AI 服务连接失败', INVALID_RESPONSE: 'AI 响应格式错误',
  INVALID_CLASSIFICATION: 'AI 分类格式错误', EMPTY_RESPONSE: 'AI 返回内容为空',
  INVALID_RECOMMENDATION: 'AI 推荐格式错误或茶叶超出候选范围',
  STREAM_INTERRUPTED: '回答传输中断', STREAM_ERROR: '流式回答异常', INCOMPLETE_ANSWER: 'AI 回答不完整',
  MISSING_CONFIG: 'AI 服务配置缺失', LOCAL_BUSY: 'AI 服务繁忙', IO_ERROR: '网络读写异常',
  CLIENT_ERROR: 'AI 客户端异常', UPSTREAM_HTTP_400: '上游请求参数错误',
  UPSTREAM_HTTP_401: '上游身份验证失败', UPSTREAM_HTTP_403: '上游拒绝访问',
  UPSTREAM_HTTP_429: '上游请求频率受限', UPSTREAM_HTTP_500: '上游服务器异常',
  UPSTREAM_HTTP_502: '上游网关异常', UPSTREAM_HTTP_503: '上游服务不可用',
  UPSTREAM_HTTP_504: '上游网关超时', INTERNAL_ERROR: '系统内部异常', AI_ERROR: 'AI 服务异常',
}

export const display = value => String(value ?? '').trim() || '—'
export const errorTypes = {
  FAILED: '问答失败', REFUND_FAILED: '积分退还异常', TIMEOUT_PENDING: '超时待核对',
}

export function emptyErrorFilters() {
  return { userId: '', requestId: '', errorType: '', errorStage: '', errorCode: '', dateRange: [], failedOnly: false }
}

export function buildErrorFilters({ userId, requestId, dateRange, errorType, errorStage, errorCode, failedOnly }) {
  const params = buildFilters({ userId, requestId, dateRange })
  const type = String(errorType ?? '').trim().toUpperCase()
  const stage = String(errorStage ?? '').trim().toUpperCase()
  const code = String(errorCode ?? '').trim()
  if (type && !Object.hasOwn(errorTypes, type)) throw new Error('异常类别不正确')
  if (stage && !Object.hasOwn(stages, stage)) throw new Error('异常阶段不正确')
  if (code && !/^[A-Za-z0-9_-]{1,64}$/.test(code)) throw new Error('异常编码格式不正确')
  if (failedOnly === true) {
    if (type === 'TIMEOUT_PENDING') throw new Error('已失败记录不能同时筛选超时待核对')
    params.failedOnly = true
  }
  if (type) params.errorType = type
  if (stage) params.errorStage = stage
  if (code) params.errorCode = code.toUpperCase()
  return params
}

export function buildSummaryParams({ errorType, page, pageSize, ...filters }) {
  return filters
}

export function checkErrorSummary(value) {
  const keys = ['totalCount', 'failedCount', 'refundFailedCount', 'timeoutPendingCount']
  if (!keys.every(k => Number.isSafeInteger(value?.[k]) && value[k] >= 0)
      || value.totalCount !== value.failedCount + value.refundFailedCount + value.timeoutPendingCount) {
    throw new Error('异常统计返回格式异常')
  }
  return value
}
export const label = (map, key) => Object.hasOwn(map, key) ? map[key] : display(key)
export const tagType = key => Object.hasOwn(colors, key) ? colors[key] : 'info'

export function errorReason(code) {
  if (!code) return '—'
  if (Object.hasOwn(reasons, code)) return reasons[code]
  if (/^UPSTREAM_HTTP_\d{3}$/.test(code)) return '上游服务异常（' + code.slice(-3) + '）'
  if (/^BIZ_\d+$/.test(code)) return '业务异常（' + code.slice(4) + '）'
  return '未识别原因（' + code + '）'
}

// 后端使用上海本地日期时间，不按浏览器所在时区再次换算。
export const dateTime = value => display(value).replace('T', ' ').slice(0, 19)

export function duration(ms, exact = false) {
  if (!Number.isFinite(ms) || ms < 0) return '—'
  if (exact) return ms + ' 毫秒'
  if (ms > 0 && ms < 10) return '< 0.01 秒'
  return (ms / 1000).toFixed(2) + ' 秒'
}

export const statusGroups = {
  NORMAL: '正常完成', FAILED_ONLY: '已失败', FINISHED: '已结束',
}

export function emptyFilters() {
  return {
    userId: '', requestId: '', teaName: '', scope: '', intent: '', status: '', dateRange: [],
    statusGroup: '', exactTeaName: false, hasDuration: false,
  }
}

// 只提交非空字段。用户 ID 按字符串传递，防止 Long 转成 JS 数字后丢失精度。
export function buildFilters(form) {
  const result = {}
  for (const field of ['userId', 'requestId', 'teaName', 'scope', 'intent', 'status', 'statusGroup']) {
    const value = String(form[field] ?? '').trim()
    if (value) result[field] = value
  }
  const { userId, requestId, teaName } = result
  if (userId && (!/^[1-9]\d{0,18}$/.test(userId) || BigInt(userId) > 9223372036854775807n)) {
    throw new Error('请输入有效的用户 ID')
  }
  if (requestId && !/^[A-Za-z0-9_-]{1,64}$/.test(requestId)) throw new Error('请求 ID 格式不正确')
  if (teaName && [...teaName].length > 100) throw new Error('茶叶名称不能超过 100 个字符')
  if (result.statusGroup) {
    if (!Object.hasOwn(statusGroups, result.statusGroup)) throw new Error('组合处理状态不正确')
    if (result.status) throw new Error('处理状态与组合处理状态不能同时使用')
  }
  if (form.exactTeaName === true) {
    if (!teaName) throw new Error('精确查询时必须填写茶叶名称')
    result.exactTeaName = true
  }
  if (form.hasDuration === true) result.hasDuration = true
  if (form.dateRange?.length) {
    const [start, end] = form.dateRange
    if (!start || !end || form.dateRange.length !== 2) throw new Error('请选择完整的日期范围')
    if (start > end) throw new Error('开始日期不能晚于结束日期')
    result.startDate = start
    result.endDate = end
  }
  return result
}
