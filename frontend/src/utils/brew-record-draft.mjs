const KEY = 'brew_record_draft_v1'
const MAX_AGE_MS = 24 * 60 * 60 * 1000

export function clearBrewRecordDraft(sessionId, taskId) {
  try {
    if (sessionId) {
      const saved = uni.getStorageSync(KEY)
      if (saved?.sessionId !== sessionId || saved.taskId !== taskId) return
    }
    try {
      uni.removeStorageSync(KEY)
    } catch {
      uni.setStorageSync(KEY, '')
    }
  } catch {
    // 会话标记已更换时，即使旧快照还在也无法恢复。
  }
}

export function writeBrewRecordDraft(sessionId, taskId, form, operationId) {
  if (!sessionId || !taskId) return
  const fields = {
    teaName: form.teaName, category: form.category, brand: form.brand,
    acquisitionMethod: form.acquisitionMethod, price: form.price, brewTemp: form.brewTemp,
    rating: form.rating, comment: form.comment, images: [...form.images]
  }
  try {
    uni.setStorageSync(KEY, { sessionId, taskId, fields, operationId, savedAt: Date.now() })
  } catch {
    // 当前页面仍保留表单。
  }
}

export function readBrewRecordDraft(sessionId, taskId) {
  if (!sessionId || !taskId) return null
  try {
    const saved = uni.getStorageSync(KEY)
    if (saved?.sessionId !== sessionId || saved.taskId !== taskId) return null
    const age = Date.now() - saved.savedAt
    const fields = saved.fields
    if (!Number.isFinite(age) || age < 0 || age > MAX_AGE_MS ||
        !fields || !['teaName', 'category', 'brand', 'acquisitionMethod', 'comment'].every(k => typeof fields[k] === 'string') ||
        !['price', 'brewTemp'].every(k => typeof fields[k] === 'string' || Number.isFinite(fields[k])) ||
        !Number.isInteger(fields.rating) || fields.rating < 0 || fields.rating > 5 ||
        !Array.isArray(fields.images) || fields.images.length > 9 || !fields.images.every(v => typeof v === 'string') ||
        !(saved.operationId === null || typeof saved.operationId === 'string')) {
      clearBrewRecordDraft(sessionId, taskId)
      return null
    }
    const { teaName, category, brand, acquisitionMethod, price, brewTemp, rating, comment, images } = fields
    return { fields: { teaName, category, brand, acquisitionMethod, price, brewTemp, rating, comment, images },
      operationId: saved.operationId }
  } catch {
    return null
  }
}
