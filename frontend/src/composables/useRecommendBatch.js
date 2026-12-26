import { computed, ref } from 'vue'

const preferenceVersion = ref(0)

export function preferencesChanged(result) {
  preferenceVersion.value++
  return result
}

export function useRecommendBatch(location, session) {
  const contextKey = computed(() => JSON.stringify([
    session.value, preferenceVersion.value, location.city, location.province,
    location.longitude, location.latitude, location.locationSource, location.coordinateSystem
  ]))
  const seenTeaIds = ref(new Set())
  const currentBatch = ref(0)
  const changingBatch = ref(false)
  const recommendData = ref(null)
  const currentRecommendations = computed(() => recommendData.value?.recommendations || [])
  // 超过接口允许的排除数量后，下一次点击从头开始。
  const hasMore = computed(() => recommendData.value?.hasMore === true && seenTeaIds.value.size <= 100)

  function resetBatch() {
    changingBatch.value = false
    currentBatch.value = 0
    seenTeaIds.value = new Set()
    recommendData.value = null
  }

  function previousTeaIds() {
    const ids = new Set(seenTeaIds.value)
    for (const card of currentRecommendations.value) ids.delete(card.teaId)
    return ids
  }

  function commitBatch(result, append, refreshCurrent = false) {
    if (!Array.isArray(result?.recommendations)) throw Error('无效推荐列表')
    const seen = refreshCurrent ? previousTeaIds() : new Set(append ? seenTeaIds.value : [])
    for (const { teaId } of result.recommendations) {
      if (!Number.isSafeInteger(teaId) || teaId <= 0 || seen.has(teaId)) throw Error('无效推荐 ID')
      seen.add(teaId)
    }
    // 刷新统计关联期间若排序发生变化，也保留原先看过的茶。
    if (refreshCurrent) {
      for (const id of seenTeaIds.value) seen.add(id)
    }
    recommendData.value = result
    seenTeaIds.value = seen
    if (!refreshCurrent) currentBatch.value = append ? currentBatch.value + 1 : 1
  }

  return { contextKey, seenTeaIds, currentBatch, changingBatch, recommendData,
    currentRecommendations, hasMore, previousTeaIds, resetBatch, commitBatch }
}
