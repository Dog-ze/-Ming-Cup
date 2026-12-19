export const SOURCE_LABELS = Object.freeze({
  TEA_CATALOG: '茶库资料',
  USER_PREFERENCE: '个人偏好',
  USER_FAVORITES: '个人收藏',
  USER_TEA_RECORDS: '品茶记录',
  USER_RECOMMEND_FEEDBACK: '推荐反馈',
  LOCAL_WEATHER: '当地天气',
  AI_GENERAL: 'AI 通用知识'
})

// SSE 与本地记录共用白名单。旧消息缺失来源时不自行推测。
export function normalizeAnswerSources(value) {
  if (!Array.isArray(value)) return []
  const codes = new Set(value.filter(code => typeof code === 'string').map(code => code.trim()))
  const sources = Object.keys(SOURCE_LABELS).filter(code => codes.has(code))
  return sources.length > 1 ? sources.filter(code => code !== 'AI_GENERAL') : sources
}

export function getAnswerSourceLabel(code) {
  return typeof code === 'string' && Object.prototype.hasOwnProperty.call(SOURCE_LABELS, code)
    ? SOURCE_LABELS[code] : ''
}
