export const MAX_FOLLOW_UPS = 3
export const MAX_LABEL_LENGTH = 30
export const MAX_QUESTION_LENGTH = 1000

function clean(value) {
  if (typeof value !== 'string' || /[\u0000-\u001f\u007f\u2028\u2029]/.test(value)) return ''
  return value.trim()
}

// SSE 和当天恢复的聊天记录使用相同的校验规则。
export function isAdjustment(question) {
  return typeof question === 'string' && question.startsWith('调整推荐：')
}

export function normalizeFollowUps(value) {
  if (!Array.isArray(value)) return []
  const result = []
  for (const item of value) {
    const label = clean(item?.label)
    const question = clean(item?.question)
    if (!label || !question || label.length > MAX_LABEL_LENGTH || question.length > MAX_QUESTION_LENGTH) continue
    if (result.some(existing => existing.label === label || existing.question === question)) continue
    result.push({ label, question })
    if (result.length === (result.every(i => isAdjustment(i.question)) ? 4 : MAX_FOLLOW_UPS)) break
  }
  return result
}

export function appendFollowUp(currentDraft, question) {
  const current = typeof currentDraft === 'string' ? currentDraft : ''
  const text = clean(question)
  const reject = reason => ({ success: false, reason, value: current })
  if (!text) return reject('INVALID')
  if (isAdjustment(text)) {
    if (current.trim() && !isAdjustment(current.trim())) return reject('DRAFT')
    return { success: true, reason: '', value: text }
  }
  if (isAdjustment(current.trim())) return reject('DRAFT')
  if (current.split(/\r?\n/).some(line => line.trim() === text)) return reject('DUPLICATE')
  const separator = current.endsWith('\n') ? '' : '\n'
  const next = current.trim() ? current + separator + text : text
  if (next.length > MAX_QUESTION_LENGTH) return reject('TOO_LONG')
  return { success: true, reason: '', value: next }
}

