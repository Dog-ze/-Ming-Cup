export const KEY = 'brew_timer_state_v1'
export const MAX = 86400
export const TTL = 48 * 3600000
export const categories = ['绿茶', '白茶', '黄茶', '青茶', '红茶', '黑茶', '花草']
export const isValidBrewTime = n => Number.isSafeInteger(n) && n > 0 && n <= MAX
export const calculateRemaining = (endTime, now = Date.now()) => Math.max(0, Math.ceil((endTime - now) / 1000))
export const clamp = n => Math.max(1, Math.min(MAX, n))
export const suggested = (task, round = task.currentRound) =>
  clamp(task.baseSeconds + (round - 1) * task.incrementSeconds)

export function formatBrewTime(seconds) {
  const n = Number.isFinite(seconds) ? Math.max(0, Math.ceil(seconds)) : 0
  return [Math.floor(n / 60), n % 60].map(v => String(v).padStart(2, '0')).join(':')
}

export function roundName(n) {
  const digits = '〇一二三四五六七八九'
  const tens = Math.floor(n / 10)
  const text = n < 10 ? digits[n] : n >= 100 ? n :
    (tens === 1 ? '' : digits[tens]) + '十' + (n % 10 ? digits[n % 10] : '')
  return '第' + text + '泡'
}

export function seed(tea = {}) {
  const category = tea.category === '乌龙茶' ? '青茶' : tea.category
  const temp = Number(tea.temperature ?? tea.brewTemp)
  const seconds = Number(tea.baseSeconds ?? tea.brewTime)
  return {
    teaId: tea.teaId == null ? null : String(tea.teaId),
    teaName: String(tea.teaName || tea.name || '').trim().slice(0, 64),
    category: categories.includes(category) ? category : '',
    temperature: Number.isInteger(temp) && temp > 0 && temp <= 100 ? temp : null,
    baseSeconds: isValidBrewTime(seconds) ? seconds : 30,
    incrementSeconds: tea.incrementSeconds ?? 10
  }
}

export function sameTea(a, b) {
  if (!a || !b) return false
  const left = seed(a)
  const right = seed(b)
  if (left.teaId && right.teaId) return left.teaId === right.teaId
  return !!left.teaName && left.teaName === right.teaName &&
    (!left.category || !right.category || left.category === right.category)
}

export function recordDraft(t) {
  let comment = '本次共冲泡' + t.rounds.length + '次\n'
  for (const r of t.rounds) {
    const part = (r.round > 1 ? '，' : '') + roundName(r.round) + r.seconds + '秒'
    if (comment.length + part.length > 499) { comment += '…'; break }
    comment += part
  }
  return { teaName: t.teaName, category: t.category, brewTemp: String(t.temperature ?? ''), comment }
}

const temperatureOK = v => v === null || (Number.isInteger(v) && v >= 1 && v <= 100)
export const incrementOK = v => v === 0 || isValidBrewTime(v)

export function restore(cache, owner, now = Date.now()) {
  if (!cache || cache.owner !== owner || !Number.isSafeInteger(cache.savedAt) ||
      now < cache.savedAt || now - cache.savedAt > TTL) return null
  const t = cache.task
  if (!t || typeof t.taskId !== 'string' || !t.taskId ||
      !(t.teaId === null || typeof t.teaId === 'string') ||
      typeof t.teaName !== 'string' || !t.teaName.trim() || t.teaName.length > 64 ||
      !(t.category === '' || categories.includes(t.category)) || !temperatureOK(t.temperature) ||
      !isValidBrewTime(t.baseSeconds) || !incrementOK(t.incrementSeconds) ||
      !isValidBrewTime(t.totalSeconds) || !Number.isSafeInteger(t.currentRound) ||
      !Array.isArray(t.rounds) || t.rounds.length !== t.currentRound - (t.status === 'FINISHED' ? 0 : 1) ||
      !Array.from(t.rounds).every((r, i) => r && r.round === i + 1 &&
        temperatureOK(r.temperature) && isValidBrewTime(r.seconds))) return null
  if (t.status === 'RUNNING') {
    const ms = t.endTime - cache.savedAt
    if (!Number.isSafeInteger(t.endTime) || ms <= 0 || ms > t.totalSeconds * 1000 || t.pausedMs !== 0) return null
    t.remainingSeconds = calculateRemaining(t.endTime, now)
  } else {
    if (t.endTime !== 0 || !Number.isSafeInteger(t.pausedMs)) return null
    if (t.status === 'PAUSED') {
      if (t.pausedMs <= 0 || t.pausedMs > t.totalSeconds * 1000) return null
      t.remainingSeconds = Math.ceil(t.pausedMs / 1000)
    } else if (t.status === 'IDLE' && t.pausedMs === 0) t.remainingSeconds = t.totalSeconds
    else if (t.status === 'FINISHED' && t.pausedMs === 0 && t.rounds.length &&
      t.rounds[t.rounds.length - 1].seconds === t.totalSeconds) t.remainingSeconds = 0
    else return null
  }
  return t
}
