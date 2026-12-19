import { ref, watch, onScopeDispose } from 'vue'
import { authToken, authSessionVersion } from '@/utils/auth-session.js'
import { fetchFavoriteStatus, setFavorite } from '@/api/favorite.js'

const FAVORITE_BATCH_SIZE = 50

// 当前 API 使用数字型茶叶 ID。拒绝缺失、非整数、非正数和无法精确表示的数字。
function isValidTeaId(id) {
  return Number.isSafeInteger(id) && id > 0
}

export function useTeaFavorite(recommendations, options = {}) {
  const operationSource = options.operationSource || 'HOME'
  const ids = ref([])
  const statusReady = ref(false)
  const statusLoading = ref(false)
  const pendingId = ref(null)
  const isFavorite = id => statusReady.value && ids.value.includes(id)
  let version = 0
  let disposed = false

  function candidateIds() {
    const cards = recommendations()
    if (!Array.isArray(cards)) throw new Error('invalid tea recommendations')
    return [...new Set(cards.map(tea => tea?.teaId).filter(isValidTeaId))]
  }

  watch(authSessionVersion, () => {
    version++
    ids.value = []
    pendingId.value = null
    statusReady.value = statusLoading.value = false
  }, { flush: 'sync' })

  onScopeDispose(() => {
    disposed = true
    version++
  })

  async function loadFavoriteStatus() {
    if (disposed) return
    const current = ++version
    const token = authToken.value
    const session = authSessionVersion.value
    const isCurrent = () => !disposed && current === version
      && token === authToken.value && session === authSessionVersion.value

    statusReady.value = false
    ids.value = []
    // 写入期间收到新的推荐列表时，等待写入结束后按最新列表重新查询。
    if (!token || pendingId.value !== null) {
      statusLoading.value = false
      return
    }

    statusLoading.value = true
    try {
      const teaIds = candidateIds()
      const merged = new Set()

      // 顺序发送，每批至多 50 款茶叶。旧请求失效后停止发送剩余批次。
      for (let i = 0; i < teaIds.length; i += FAVORITE_BATCH_SIZE) {
        if (!isCurrent()) return
        const batch = teaIds.slice(i, i + FAVORITE_BATCH_SIZE)
        const result = await fetchFavoriteStatus(batch)
        if (!isCurrent()) return

        // 后端返回本批中已收藏的 ID 数组。错误格式不能当成“全部未收藏”。
        const allowedIds = new Set(batch)
        if (!Array.isArray(result)) throw new Error('invalid favorite status data')
        for (const id of result) {
          if (!isValidTeaId(id) || !allowedIds.has(id)) throw new Error('invalid favorite status data')
          merged.add(id)
        }
      }

      if (!isCurrent()) return
      // 只有全部成功才提交，任何中间批次失败都不暴露部分查询结果。
      ids.value = [...merged]
      statusReady.value = true
    } catch {
      // 请求层已提示接口错误。未知状态保留重试入口。
      if (isCurrent()) {
        ids.value = []
        statusReady.value = false
      }
    } finally {
      if (isCurrent()) statusLoading.value = false
    }
  }

  async function toggleFavorite(id) {
    if (disposed || !authToken.value || pendingId.value !== null || statusLoading.value) return
    if (!isValidTeaId(id)) return
    if (!statusReady.value) return loadFavoriteStatus()
    const recommendation = recommendations().find(tea => tea?.teaId === id)
    if (!recommendation) return
    const targetActive = !isFavorite(id)
    const token = authToken.value
    const session = authSessionVersion.value
    const current = version
    const sameSession = () => !disposed && session === authSessionVersion.value && token === authToken.value
    pendingId.value = id
    try {
      const active = await setFavorite(id, targetActive, {
        operationSource,
        recommendLogId: targetActive && operationSource === 'HOME'
          ? recommendation.recommendLogId ?? null : null
      })
      if (!sameSession()) return
      if (typeof active !== 'boolean' || active !== targetActive) {
        statusReady.value = false
        return
      }
      if (current === version) {
        ids.value = active ? [...new Set([...ids.value, id])] : ids.value.filter(item => item !== id)
      }
      uni.showToast({ title: active ? '已收藏' : '已取消收藏', icon: 'none' })
    } catch {
      if (sameSession()) statusReady.value = false
    } finally {
      if (sameSession()) {
        pendingId.value = null
        if (!statusReady.value) await loadFavoriteStatus()
      }
    }
  }

  return { isFavorite, pendingId, statusReady, statusLoading, loadFavoriteStatus, toggleFavorite }
}
