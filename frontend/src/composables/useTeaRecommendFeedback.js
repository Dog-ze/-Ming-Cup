import { ref, watch, onScopeDispose } from 'vue'
import { authToken, authSessionVersion } from '@/utils/auth-session.js'
import { fetchFeedbackStatus, saveFeedback, removeFeedback } from '@/api/recommend-feedback.js'

export function useTeaRecommendFeedback(recommendations) {
  const feedbackMap = ref({})
  const feedbackLoading = ref(false)
  const feedbackReady = ref(false)
  const pendingFeedbackId = ref(null)
  let version = 0
  let reloadRequested = false
  let disposed = false

  function candidateIds() {
    return [...new Set(recommendations().map(card => card?.teaId).filter(id => id != null))]
  }

  function getFeedback(teaId) {
    return feedbackMap.value[String(teaId)] ?? 0
  }

  watch(authSessionVersion, () => {
    version++
    feedbackMap.value = {}
    feedbackReady.value = feedbackLoading.value = false
    pendingFeedbackId.value = null
    reloadRequested = false
  }, { flush: 'sync' })

  async function loadFeedbackStatus() {
    if (disposed) return
    if (pendingFeedbackId.value !== null) {
      reloadRequested = true
      return
    }
    const current = ++version
    feedbackReady.value = false
    if (!authToken.value) {
      feedbackMap.value = {}
      feedbackLoading.value = false
      return
    }
    const teaIds = candidateIds()
    feedbackLoading.value = true
    try {
      const requests = []
      for (let i = 0; i < teaIds.length; i += 50) {
        requests.push(fetchFeedbackStatus(teaIds.slice(i, i + 50)))
      }
      const chunks = await Promise.all(requests)
      if (disposed || current !== version) return
      const nextMap = {}
      const allowedIds = new Set(teaIds.map(String))
      for (const rows of chunks) {
        if (!Array.isArray(rows)) throw new Error('invalid feedback data')
        for (const row of rows) {
          const id = String(row?.teaId)
          if (allowedIds.has(id) && (row.feedback === 1 || row.feedback === -1)) {
            nextMap[id] = row.feedback
          }
        }
      }
      feedbackMap.value = nextMap
      feedbackReady.value = true
    } catch {
      if (!disposed && current === version) feedbackReady.value = false
    } finally {
      if (!disposed && current === version) feedbackLoading.value = false
    }
  }

  async function toggleFeedback(teaId, targetFeedback) {
    if (disposed || !authToken.value || pendingFeedbackId.value !== null || feedbackLoading.value) return
    if (targetFeedback !== 1 && targetFeedback !== -1) return
    if (!feedbackReady.value) return loadFeedbackStatus()
    if (!candidateIds().includes(teaId)) return
    const session = authSessionVersion.value
    const nextFeedback = getFeedback(teaId) === targetFeedback ? 0 : targetFeedback
    pendingFeedbackId.value = teaId
    try {
      const result = nextFeedback === 0 ? await removeFeedback(teaId) : await saveFeedback(teaId, nextFeedback)
      if (disposed || session !== authSessionVersion.value) return
      if (result !== nextFeedback) {
        feedbackReady.value = false
        return
      }
      feedbackMap.value = { ...feedbackMap.value, [String(teaId)]: result }
      uni.showToast({ title: result === 1 ? '已标记感兴趣' : result === -1 ? '已标记不感兴趣' : '已取消反馈', icon: 'none' })
    } catch {
      if (!disposed && session === authSessionVersion.value) feedbackReady.value = false
    } finally {
      if (!disposed && session === authSessionVersion.value) {
        pendingFeedbackId.value = null
        const shouldReload = reloadRequested || !feedbackReady.value
        reloadRequested = false
        if (shouldReload) await loadFeedbackStatus()
      }
    }
  }

  watch(() => candidateIds().join(','), loadFeedbackStatus, { immediate: true })
  onScopeDispose(() => { disposed = true; version++ })
  return { getFeedback, feedbackLoading, feedbackReady, pendingFeedbackId, loadFeedbackStatus, toggleFeedback }
}
